package com.mockmate.app.core.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

data class SubtitleOverlayState(
    val header: String = "",
    val body: String = "",
    val badge: String = "",
)

/**
 * 纯函数文本换行与截断工具，供单元测试与窄屏兜底逻辑复用。
 */
fun formatSubtitleLines(
    body: String,
    maxCharsPerLine: Int = 20,
    maxLines: Int = 4,
): List<String> {
    val clean = body.trim().replace("\r\n", "\n")
    if (clean.isEmpty() || maxCharsPerLine <= 0 || maxLines <= 0) return emptyList()
    val lines = mutableListOf<String>()
    var truncated = false
    for (paragraph in clean.split('\n')) {
        val trimmed = paragraph.trim()
        if (trimmed.isEmpty()) continue
        var idx = 0
        while (idx < trimmed.length) {
            if (lines.size >= maxLines) {
                truncated = true
                break
            }
            val end = minOf(idx + maxCharsPerLine, trimmed.length)
            lines.add(trimmed.substring(idx, end))
            idx = end
        }
        if (truncated) break
    }
    if (truncated && lines.isNotEmpty()) {
        val last = lines.last()
        lines[lines.lastIndex] = if (last.length >= 2) {
            last.dropLast(1) + "…"
        } else {
            "$last…"
        }
    }
    return lines
}

/**
 * 将当前题号、状态与题干字幕渲染到可复用的 ARGB_8888 Bitmap 纹理。
 * 仅在 SubtitleOverlayState 发生变化时重绘，避免每帧分配对象。
 */
class SubtitleOverlayRenderer {
    private val bitmap: Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 15, 23, 42)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(147, 197, 253)
        textSize = 24f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(254, 215, 170)
        textSize = 22f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        typeface = Typeface.DEFAULT
    }

    private var lastState: SubtitleOverlayState? = null
    private var dirty: Boolean = true

    fun update(state: SubtitleOverlayState) {
        if (state == lastState) return
        lastState = state
        redraw(state)
        dirty = true
    }

    fun consumeBitmapIfDirty(): Bitmap? {
        if (!dirty) return null
        dirty = false
        return bitmap
    }

    fun release() {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }

    private fun redraw(state: SubtitleOverlayState) {
        bitmap.eraseColor(Color.TRANSPARENT)
        if (state.header.isBlank() && state.body.isBlank() && state.badge.isBlank()) {
            return
        }
        val rect = RectF(20f, 8f, WIDTH - 20f, HEIGHT - 8f)
        canvas.drawRoundRect(rect, 22f, 22f, cardPaint)
        canvas.drawRoundRect(rect, 22f, 22f, borderPaint)

        val textLeft = rect.left + 24f
        val textWidth = (rect.width() - 48f).toInt().coerceAtLeast(100)
        var y = rect.top + 38f
        if (state.header.isNotBlank() || state.badge.isNotBlank()) {
            if (state.header.isNotBlank()) {
                canvas.drawText(state.header, textLeft, y, headerPaint)
            }
            if (state.badge.isNotBlank()) {
                canvas.drawText(state.badge, rect.right - 24f, y, badgePaint)
            }
            y += 14f
        } else {
            y = rect.top + 20f
        }

        if (state.body.isNotBlank()) {
            val layout = StaticLayout.Builder
                .obtain(state.body.trim(), 0, state.body.trim().length, bodyPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(4f, 1.08f)
                .setIncludePad(false)
                .setMaxLines(4)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            canvas.save()
            canvas.translate(textLeft, y)
            layout.draw(canvas)
            canvas.restore()
        }
    }

    companion object {
        const val WIDTH = 720
        const val HEIGHT = 260
    }
}
