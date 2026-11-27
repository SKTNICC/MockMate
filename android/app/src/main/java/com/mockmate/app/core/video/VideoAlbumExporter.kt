package com.mockmate.app.core.video

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class VideoExportResult(
    val ok: Boolean,
    val displayName: String? = null,
    val message: String,
)

/**
 * M4 显式导出工具：在用户明确确认脱离账号隔离后，将私有 MP4 副本写入系统相册
 * （API 29+ MediaStore Movies/MockMate，API 26-28 SAF CreateDocument）。
 */
object VideoAlbumExporter {
    fun buildExportDisplayName(
        roleId: String,
        questionPosition: Int,
        timestampMs: Long = System.currentTimeMillis(),
    ): String {
        val safeRole = roleId
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .trim('_')
            .ifEmpty { "interview" }
        val pos = questionPosition.coerceAtLeast(1)
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }
        return "MockMate_${safeRole}_Q${pos}_${fmt.format(Date(timestampMs))}.mp4"
    }

    fun exportToSystemGallery(
        context: Context,
        sourceFile: File,
        displayName: String,
    ): VideoExportResult {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return VideoExportResult(false, message = "导出失败：本地录像文件不存在或为空")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return VideoExportResult(false, message = "当前系统版本需使用文档选择器导出")
        }
        val resolver = context.applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MockMate")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return VideoExportResult(false, message = "无法在系统相册中创建导出文件")
        return try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("无法打开相册输出流")
            out.use { dst ->
                FileInputStream(sourceFile).use { src ->
                    src.copyTo(dst, bufferSize = 64 * 1024)
                }
                dst.flush()
            }
            val done = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            VideoExportResult(
                ok = true,
                displayName = displayName,
                message = "已导出到系统相册 Movies/MockMate/$displayName（已脱离应用账号隔离）",
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            VideoExportResult(false, message = "导出到相册失败：${e.javaClass.simpleName}")
        }
    }

    fun exportToDocumentUri(
        context: Context,
        sourceFile: File,
        targetUri: Uri,
        displayName: String,
    ): VideoExportResult {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return VideoExportResult(false, message = "导出失败：本地录像文件不存在或为空")
        }
        return try {
            val out = context.applicationContext.contentResolver.openOutputStream(targetUri)
                ?: return VideoExportResult(false, message = "无法写入所选导出位置")
            out.use { dst ->
                FileInputStream(sourceFile).use { src ->
                    src.copyTo(dst, bufferSize = 64 * 1024)
                }
                dst.flush()
            }
            VideoExportResult(
                ok = true,
                displayName = displayName,
                message = "已导出视频副本 $displayName（已脱离应用账号隔离）",
            )
        } catch (e: Exception) {
            VideoExportResult(false, message = "导出失败：${e.javaClass.simpleName}")
        }
    }
}
