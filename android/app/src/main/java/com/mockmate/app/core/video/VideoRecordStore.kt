package com.mockmate.app.core.video

import android.content.Context
import com.mockmate.app.core.session.AesGcmPrefs
import com.mockmate.app.core.session.SecureRead
import com.mockmate.app.core.session.SecureWrite
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface VideoRecordStorage {
    fun stagingDir(accountId: String, sessionId: String, questionId: String): File
    fun finalVideoFile(accountId: String, sessionId: String, questionId: String): File
    fun readManifest(accountId: String, sessionId: String, questionId: String): QuestionStagingManifest?
    fun writeManifest(manifest: QuestionStagingManifest): Boolean
    fun clearStaging(accountId: String, sessionId: String, questionId: String)
    fun listPendingStagingKeys(accountId: String): List<Pair<String, String>>
    fun upsertRecord(record: LocalVideoRecord): Boolean
    fun getQuestionRecord(accountId: String, sessionId: String, questionId: String): LocalVideoRecord?
    fun listForSession(accountId: String, sessionId: String): List<LocalVideoRecord>
    fun listForAccount(accountId: String): List<LocalVideoRecord>
    fun totalBytesForAccount(accountId: String): Long
    fun deleteQuestion(accountId: String, sessionId: String, questionId: String): Boolean
    fun deleteSession(accountId: String, sessionId: String): Boolean
    fun clearAccount(accountId: String): Boolean
}

/**
 * 单题分段清单暂存与成品录像索引存储。
 * 私有目录严格按 sha256(accountId) 分区，账号 B 无法列出、读取或删除账号 A 的录像。
 */
class VideoRecordStore(
    context: Context,
    private val root: File = context.filesDir,
) : VideoRecordStorage {
    private val prefs = AesGcmPrefs(
        context,
        preferencesName = PREFS_NAME,
        keyAlias = "mockmate_video_records_key",
    )
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun accountKey(accountId: String): String =
        "records_${digest(accountId).take(40)}"

    private fun accountHash(accountId: String): String = digest(accountId).take(32)
    private fun idHash(id: String): String = digest(id).take(32)

    override fun stagingDir(accountId: String, sessionId: String, questionId: String): File =
        File(
            File(File(File(File(root, "videos"), "staging"), accountHash(accountId)), idHash(sessionId)),
            idHash(questionId),
        )

    override fun finalVideoFile(accountId: String, sessionId: String, questionId: String): File =
        File(
            File(File(File(File(root, "videos"), "final"), accountHash(accountId)), idHash(sessionId)),
            "${idHash(questionId)}.mp4",
        )

    override fun readManifest(
        accountId: String,
        sessionId: String,
        questionId: String,
    ): QuestionStagingManifest? = synchronized(lock) {
        val file = File(stagingDir(accountId, sessionId, questionId), MANIFEST_NAME)
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<QuestionStagingManifest>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    override fun writeManifest(manifest: QuestionStagingManifest): Boolean = synchronized(lock) {
        val dir = stagingDir(manifest.accountId, manifest.sessionId, manifest.questionId)
        dir.mkdirs()
        val target = File(dir, MANIFEST_NAME)
        val part = File(dir, ".part-$MANIFEST_NAME")
        return try {
            val encoded = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
            FileOutputStream(part).use { out ->
                out.write(encoded)
                out.flush()
                out.fd.sync()
            }
            target.delete()
            if (!part.renameTo(target)) {
                part.delete()
                false
            } else {
                true
            }
        } catch (_: Exception) {
            part.delete()
            false
        }
    }

    override fun clearStaging(accountId: String, sessionId: String, questionId: String) {
        synchronized(lock) {
            stagingDir(accountId, sessionId, questionId).deleteRecursively()
        }
    }

    override fun listPendingStagingKeys(accountId: String): List<Pair<String, String>> =
        synchronized(lock) {
            val accountStaging = File(File(File(root, "videos"), "staging"), accountHash(accountId))
            if (!accountStaging.exists()) return emptyList()
            val out = mutableListOf<Pair<String, String>>()
            accountStaging.listFiles()?.filter { it.isDirectory }?.forEach { sessionDir ->
                sessionDir.listFiles()?.filter { it.isDirectory }?.forEach { questionDir ->
                    val manifestFile = File(questionDir, MANIFEST_NAME)
                    if (manifestFile.exists()) {
                        runCatching {
                            json.decodeFromString<QuestionStagingManifest>(
                                manifestFile.readText(Charsets.UTF_8),
                            )
                        }.getOrNull()?.let { m ->
                            if (m.accountId == accountId) {
                                out.add(m.sessionId to m.questionId)
                            }
                        }
                    }
                }
            }
            out
        }

    override fun upsertRecord(record: LocalVideoRecord): Boolean = synchronized(lock) {
        val current = readAccountListLocked(record.accountId).toMutableList()
        val idx = current.indexOfFirst {
            it.sessionId == record.sessionId && it.questionId == record.questionId
        }
        if (idx >= 0) current[idx] = record else current.add(record)
        writeAccountListLocked(record.accountId, current)
    }

    override fun getQuestionRecord(
        accountId: String,
        sessionId: String,
        questionId: String,
    ): LocalVideoRecord? = synchronized(lock) {
        val found = readAccountListLocked(accountId).firstOrNull {
            it.sessionId == sessionId && it.questionId == questionId
        } ?: return null
        projectAvailability(found)
    }

    override fun listForSession(accountId: String, sessionId: String): List<LocalVideoRecord> =
        synchronized(lock) {
            readAccountListLocked(accountId)
                .filter { it.sessionId == sessionId }
                .sortedBy { it.questionPosition }
                .map(::projectAvailability)
        }

    override fun listForAccount(accountId: String): List<LocalVideoRecord> = synchronized(lock) {
        readAccountListLocked(accountId)
            .sortedWith(compareByDescending<LocalVideoRecord> { it.updatedAt }.thenBy { it.questionPosition })
            .map(::projectAvailability)
    }

    override fun totalBytesForAccount(accountId: String): Long =
        listForAccount(accountId).sumOf { record ->
            if (record.status == VideoRecordStatus.COMPLETE || record.status == VideoRecordStatus.PARTIAL) {
                File(record.filePath).takeIf { it.exists() }?.length() ?: 0L
            } else {
                0L
            }
        }

    override fun deleteQuestion(accountId: String, sessionId: String, questionId: String): Boolean =
        synchronized(lock) {
            stagingDir(accountId, sessionId, questionId).deleteRecursively()
            finalVideoFile(accountId, sessionId, questionId).delete()
            val updated = readAccountListLocked(accountId).filterNot {
                it.sessionId == sessionId && it.questionId == questionId
            }
            writeAccountListLocked(accountId, updated)
        }

    override fun deleteSession(accountId: String, sessionId: String): Boolean = synchronized(lock) {
        File(File(File(File(root, "videos"), "staging"), accountHash(accountId)), idHash(sessionId)).deleteRecursively()
        File(File(File(File(root, "videos"), "final"), accountHash(accountId)), idHash(sessionId)).deleteRecursively()
        val updated = readAccountListLocked(accountId).filterNot { it.sessionId == sessionId }
        writeAccountListLocked(accountId, updated)
    }

    override fun clearAccount(accountId: String): Boolean = synchronized(lock) {
        File(File(File(root, "videos"), "staging"), accountHash(accountId)).deleteRecursively()
        File(File(File(root, "videos"), "final"), accountHash(accountId)).deleteRecursively()
        prefs.remove(accountKey(accountId))
    }

    private fun readAccountListLocked(accountId: String): List<LocalVideoRecord> {
        return when (val read = prefs.read(accountKey(accountId))) {
            is SecureRead.Present -> runCatching {
                json.decodeFromString<List<LocalVideoRecord>>(read.value)
            }.getOrDefault(emptyList())
            else -> emptyList()
        }
    }

    private fun writeAccountListLocked(accountId: String, records: List<LocalVideoRecord>): Boolean =
        prefs.write(accountKey(accountId), json.encodeToString(records)) == SecureWrite.Ok

    private fun projectAvailability(record: LocalVideoRecord): LocalVideoRecord {
        if (record.status == VideoRecordStatus.COMPLETE || record.status == VideoRecordStatus.PARTIAL) {
            val file = File(record.filePath)
            if (!file.exists() || file.length() <= 0L) {
                return record.copy(
                    status = VideoRecordStatus.UNAVAILABLE,
                    byteLength = 0L,
                    issueReason = "本地视频不可用（文件已被清理或不在当前设备）",
                )
            }
        }
        return record
    }

    companion object {
        const val PREFS_NAME = "mockmate_video_records"
        const val MANIFEST_NAME = "manifest.json"
    }
}

/**
 * 进程重启后恢复遗留的 staging 分段：逐一校验并尽最大努力组装已封存部分，标为 PARTIAL 或 UNAVAILABLE。
 */
fun VideoRecordStorage.recoverPendingStaging(
    accountId: String,
    assembler: VideoQuestionAssembler,
): Int {
    var recovered = 0
    for ((sessionId, questionId) in listPendingStagingKeys(accountId)) {
        val manifest = readManifest(accountId, sessionId, questionId) ?: continue
        val finalFile = finalVideoFile(accountId, sessionId, questionId)
        val stageDir = stagingDir(accountId, sessionId, questionId)
        val patchedManifest = manifest.copy(
            hadFailureOrFallback = true,
            issueNotes = (manifest.issueNotes + "录制曾因应用中断而提前结束").distinct(),
        )
        val assembled = assembler.assemble(patchedManifest, stageDir, finalFile)
        val existing = getQuestionRecord(accountId, sessionId, questionId)
        upsertRecord(
            LocalVideoRecord(
                accountId = accountId,
                sessionId = sessionId,
                questionId = questionId,
                questionPosition = manifest.questionPosition,
                roleId = manifest.roleId,
                level = manifest.level,
                promptPreview = manifest.promptPreview,
                filePath = assembled.finalFile?.absolutePath ?: finalFile.absolutePath,
                status = assembled.status,
                durationMs = assembled.durationMs,
                byteLength = assembled.byteLength,
                segmentCount = assembled.assembledSegmentCount,
                issueReason = assembled.issueReason,
                createdAt = existing?.createdAt ?: manifest.updatedAt,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        clearStaging(accountId, sessionId, questionId)
        recovered += 1
    }
    return recovered
}

class InMemoryVideoRecordStorage(private val root: File) : VideoRecordStorage {
    private val manifests = mutableMapOf<String, QuestionStagingManifest>()
    private val records = mutableMapOf<String, MutableList<LocalVideoRecord>>()

    private fun key(accountId: String, sessionId: String, questionId: String) =
        "$accountId/$sessionId/$questionId"

    override fun stagingDir(accountId: String, sessionId: String, questionId: String): File =
        File(File(File(File(root, "staging"), accountId), sessionId), questionId)

    override fun finalVideoFile(accountId: String, sessionId: String, questionId: String): File =
        File(File(File(File(root, "final"), accountId), sessionId), "$questionId.mp4")

    override fun readManifest(accountId: String, sessionId: String, questionId: String): QuestionStagingManifest? =
        manifests[key(accountId, sessionId, questionId)]

    override fun writeManifest(manifest: QuestionStagingManifest): Boolean {
        manifests[key(manifest.accountId, manifest.sessionId, manifest.questionId)] = manifest
        return true
    }

    override fun clearStaging(accountId: String, sessionId: String, questionId: String) {
        manifests.remove(key(accountId, sessionId, questionId))
        stagingDir(accountId, sessionId, questionId).deleteRecursively()
    }

    override fun listPendingStagingKeys(accountId: String): List<Pair<String, String>> =
        manifests.values.filter { it.accountId == accountId }.map { it.sessionId to it.questionId }

    override fun upsertRecord(record: LocalVideoRecord): Boolean {
        val list = records.getOrPut(record.accountId) { mutableListOf() }
        val idx = list.indexOfFirst { it.sessionId == record.sessionId && it.questionId == record.questionId }
        if (idx >= 0) list[idx] = record else list.add(record)
        return true
    }

    override fun getQuestionRecord(accountId: String, sessionId: String, questionId: String): LocalVideoRecord? =
        records[accountId]?.firstOrNull { it.sessionId == sessionId && it.questionId == questionId }?.let(::project)

    override fun listForSession(accountId: String, sessionId: String): List<LocalVideoRecord> =
        records[accountId].orEmpty().filter { it.sessionId == sessionId }.sortedBy { it.questionPosition }.map(::project)

    override fun listForAccount(accountId: String): List<LocalVideoRecord> =
        records[accountId].orEmpty().sortedByDescending { it.updatedAt }.map(::project)

    override fun totalBytesForAccount(accountId: String): Long =
        listForAccount(accountId).sumOf {
            if (it.status == VideoRecordStatus.COMPLETE || it.status == VideoRecordStatus.PARTIAL) {
                File(it.filePath).takeIf { f -> f.exists() }?.length() ?: 0L
            } else {
                0L
            }
        }

    override fun deleteQuestion(accountId: String, sessionId: String, questionId: String): Boolean {
        clearStaging(accountId, sessionId, questionId)
        finalVideoFile(accountId, sessionId, questionId).delete()
        records[accountId]?.removeAll { it.sessionId == sessionId && it.questionId == questionId }
        return true
    }

    override fun deleteSession(accountId: String, sessionId: String): Boolean {
        manifests.keys.removeAll { it.startsWith("$accountId/$sessionId/") }
        File(File(File(root, "staging"), accountId), sessionId).deleteRecursively()
        File(File(File(root, "final"), accountId), sessionId).deleteRecursively()
        records[accountId]?.removeAll { it.sessionId == sessionId }
        return true
    }

    override fun clearAccount(accountId: String): Boolean {
        manifests.keys.removeAll { it.startsWith("$accountId/") }
        File(File(root, "staging"), accountId).deleteRecursively()
        File(File(root, "final"), accountId).deleteRecursively()
        records.remove(accountId)
        return true
    }

    private fun project(record: LocalVideoRecord): LocalVideoRecord {
        if (record.status == VideoRecordStatus.COMPLETE || record.status == VideoRecordStatus.PARTIAL) {
            val f = File(record.filePath)
            if (!f.exists() || f.length() <= 0L) {
                return record.copy(
                    status = VideoRecordStatus.UNAVAILABLE,
                    byteLength = 0L,
                    issueReason = "本地视频不可用（文件已被清理或不在当前设备）",
                )
            }
        }
        return record
    }
}
