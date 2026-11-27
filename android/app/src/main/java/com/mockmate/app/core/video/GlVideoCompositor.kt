package com.mockmate.app.core.video

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * M4 应用内 OpenGL ES 2.0 实时合帧舞台：
 * 底层：预置数字人主屏（listening / thinking / speaking，状态切换零黑屏）；
 * 中层：左上角前置摄像头自拍小窗（圆角裁切 + center-crop）；
 * 顶层：底部半透明题干字幕纹理（仅内容变化时更新）。
 *
 * 同一帧同时渲染到屏幕预览 Surface 与 MediaCodec 编码输入 Surface，不依赖系统录屏权限。
 */
class GlVideoCompositor(private val context: Context) {
    private val appContext = context.applicationContext
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var previewSurface: Surface? = null
    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewWidth: Int = VIDEO_WIDTH
    private var previewHeight: Int = VIDEO_HEIGHT

    private var encoderSurface: Surface? = null
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderStartNanos: Long = 0L
    private var lastEncoderPtsNanos: Long = -1L
    private var onEncoderFrame: (() -> Unit)? = null

    private var oesProgram: Int = 0
    private var rgbaProgram: Int = 0
    private var quadBuffer: FloatBuffer? = null

    private class DigitalSlot(
        val state: DigitalHumanState,
        val texId: Int,
        val surfaceTexture: SurfaceTexture,
        val surface: Surface,
        val player: MediaPlayer,
        val matrix: FloatArray = FloatArray(16).apply { Matrix.setIdentityM(this, 0) },
        @Volatile var hasFrame: Boolean = false,
        var videoWidth: Int = VIDEO_WIDTH,
        var videoHeight: Int = VIDEO_HEIGHT,
    )

    private val slots = mutableMapOf<DigitalHumanState, DigitalSlot>()
    private var currentState: DigitalHumanState = DigitalHumanState.LISTENING

    private var cameraTexId: Int = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private val cameraMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    @Volatile private var cameraHasFrame = false
    private var cameraWidth = 720
    private var cameraHeight = 960
    private var cameraRotationDegrees = 0

    private var subtitleTexId: Int = 0
    private var subtitleRenderer: SubtitleOverlayRenderer? = null
    private var hasSubtitleContent = false

    @Volatile private var started = false
    @Volatile private var released = false

    private val renderTick = object : Runnable {
        override fun run() {
            if (!started || released) return
            renderFrame()
            handler?.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

    fun start() {
        if (started || released) return
        val latch = CountDownLatch(1)
        val ht = HandlerThread("MockMateGlStage").apply { start() }
        val h = Handler(ht.looper)
        thread = ht
        handler = h
        h.post {
            runCatching {
                initEgl()
                initShadersAndBuffers()
                initDigitalHumanSlots()
                initCameraTexture()
                initSubtitleTexture()
                started = true
            }
            latch.countDown()
            if (started) {
                h.post(renderTick)
            }
        }
        latch.await(3, TimeUnit.SECONDS)
    }

    fun attachPreview(surface: Surface, width: Int, height: Int) {
        handler?.post {
            if (released || eglDisplay == EGL14.EGL_NO_DISPLAY) return@post
            destroyPreviewSurface()
            if (!surface.isValid) return@post
            previewSurface = surface
            previewWidth = width.coerceAtLeast(1)
            previewHeight = height.coerceAtLeast(1)
            val attrs = intArrayOf(EGL14.EGL_NONE)
            previewEglSurface = runCatching {
                EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attrs, 0)
            }.getOrDefault(EGL14.EGL_NO_SURFACE)
        }
    }

    fun detachPreview() {
        val latch = CountDownLatch(1)
        val posted = handler?.post {
            destroyPreviewSurface()
            latch.countDown()
        } ?: false
        if (posted) latch.await(1, TimeUnit.SECONDS)
    }

    fun attachEncoderSurface(
        surface: Surface,
        startNanos: Long,
        onFrameSubmitted: () -> Unit,
    ) {
        val latch = CountDownLatch(1)
        val posted = handler?.post {
            destroyEncoderSurface()
            if (!released && surface.isValid && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                encoderSurface = surface
                encoderStartNanos = startNanos
                lastEncoderPtsNanos = -1L
                onEncoderFrame = onFrameSubmitted
                encoderEglSurface = runCatching {
                    EGL14.eglCreateWindowSurface(
                        eglDisplay,
                        eglConfig,
                        surface,
                        intArrayOf(EGL14.EGL_NONE),
                        0,
                    )
                }.getOrDefault(EGL14.EGL_NO_SURFACE)
            }
            latch.countDown()
        } ?: false
        if (posted) latch.await(1, TimeUnit.SECONDS)
    }

    fun detachEncoderSurface() {
        val latch = CountDownLatch(1)
        val posted = handler?.post {
            destroyEncoderSurface()
            latch.countDown()
        } ?: false
        if (posted) latch.await(1, TimeUnit.SECONDS)
    }

    fun setDigitalHumanState(state: DigitalHumanState) {
        handler?.post {
            if (released) return@post
            val resolved = if (state == DigitalHumanState.SPEAKING &&
                DigitalHumanCatalog.SPEAKING_USING_THINKING_FALLBACK
            ) {
                DigitalHumanState.THINKING
            } else {
                state
            }
            if (currentState == resolved) return@post
            currentState = resolved
            slots.forEach { (slotState, slot) ->
                runCatching {
                    if (slotState == resolved) {
                        if (!slot.player.isPlaying) slot.player.start()
                    } else {
                        if (slot.player.isPlaying) slot.player.pause()
                    }
                }
            }
        }
    }

    fun setSubtitle(state: SubtitleOverlayState) {
        handler?.post {
            if (released) return@post
            hasSubtitleContent = state.header.isNotBlank() ||
                state.body.isNotBlank() ||
                state.badge.isNotBlank()
            subtitleRenderer?.update(state)
        }
    }

    fun provideCameraSurface(request: SurfaceRequest) {
        val h = handler ?: run {
            request.willNotProvideSurface()
            return
        }
        h.post {
            if (released || cameraTexId == 0) {
                request.willNotProvideSurface()
                return@post
            }
            cameraSurface?.release()
            cameraSurfaceTexture?.release()
            cameraHasFrame = false

            val res = request.resolution
            cameraWidth = res.width.coerceAtLeast(1)
            cameraHeight = res.height.coerceAtLeast(1)

            val st = SurfaceTexture(cameraTexId).apply {
                setDefaultBufferSize(cameraWidth, cameraHeight)
                setOnFrameAvailableListener { cameraHasFrame = true }
            }
            val surface = Surface(st)
            cameraSurfaceTexture = st
            cameraSurface = surface

            request.setTransformationInfoListener(
                { runnable -> h.post(runnable) },
            ) { info ->
                cameraRotationDegrees = info.rotationDegrees
            }
            request.provideSurface(surface, { runnable -> h.post(runnable) }) {
                if (cameraSurface === surface) {
                    cameraSurface = null
                    cameraHasFrame = false
                }
                surface.release()
                if (cameraSurfaceTexture === st) {
                    cameraSurfaceTexture = null
                }
                st.release()
            }
        }
    }

    fun clearCamera() {
        handler?.post {
            cameraHasFrame = false
            cameraSurface?.release()
            cameraSurface = null
            cameraSurfaceTexture?.release()
            cameraSurfaceTexture = null
        }
    }

    fun release() {
        if (released) return
        released = true
        started = false
        val latch = CountDownLatch(1)
        val posted = handler?.post {
            destroyEncoderSurface()
            destroyPreviewSurface()
            slots.values.forEach { slot ->
                runCatching { slot.player.stop() }
                runCatching { slot.player.release() }
                runCatching { slot.surface.release() }
                runCatching { slot.surfaceTexture.release() }
            }
            slots.clear()
            cameraSurface?.release()
            cameraSurface = null
            cameraSurfaceTexture?.release()
            cameraSurfaceTexture = null
            subtitleRenderer?.release()
            subtitleRenderer = null
            if (oesProgram != 0) GLES20.glDeleteProgram(oesProgram)
            if (rgbaProgram != 0) GLES20.glDeleteProgram(rgbaProgram)
            releaseEgl()
            latch.countDown()
        } ?: false
        if (posted) latch.await(2, TimeUnit.SECONDS)
        thread?.quitSafely()
        thread = null
        handler = null
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            "eglChooseConfig failed"
        }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay,
            eglConfig,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0,
        )
        pbufferSurface = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0,
        )
        EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
    }

    private fun initShadersAndBuffers() {
        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )
        quadBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(quad)
                position(0)
            }
        oesProgram = buildProgram(VERTEX_SHADER, FRAGMENT_OES_SHADER)
        rgbaProgram = buildProgram(VERTEX_SHADER, FRAGMENT_RGBA_SHADER)
    }

    private fun initDigitalHumanSlots() {
        for (state in DigitalHumanCatalog.activeDecodedStates()) {
            val texId = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            val st = SurfaceTexture(texId).apply {
                setDefaultBufferSize(VIDEO_WIDTH, VIDEO_HEIGHT)
            }
            val surface = Surface(st)
            val player = MediaPlayer().apply {
                appContext.resources.openRawResourceFd(DigitalHumanCatalog.rawResId(state)).use { afd ->
                    setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                }
                setSurface(surface)
                setVolume(0f, 0f)
                isLooping = true
                prepare()
            }
            val slot = DigitalSlot(
                state = state,
                texId = texId,
                surfaceTexture = st,
                surface = surface,
                player = player,
                videoWidth = player.videoWidth.takeIf { it > 0 } ?: VIDEO_WIDTH,
                videoHeight = player.videoHeight.takeIf { it > 0 } ?: VIDEO_HEIGHT,
            )
            st.setOnFrameAvailableListener { slot.hasFrame = true }
            player.start()
            if (state != currentState) {
                // 保持首帧预热后暂停，减小多解码器并行占用。
                handler?.postDelayed({
                    if (!released && currentState != state) {
                        runCatching { if (player.isPlaying) player.pause() }
                    }
                }, 120)
            }
            slots[state] = slot
        }
    }

    private fun initCameraTexture() {
        cameraTexId = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    }

    private fun initSubtitleTexture() {
        subtitleTexId = createTexture(GLES20.GL_TEXTURE_2D)
        subtitleRenderer = SubtitleOverlayRenderer()
    }

    private fun renderFrame() {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || pbufferSurface == EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)

        val activeSlot = slots[currentState] ?: slots[DigitalHumanState.LISTENING]
        activeSlot?.let {
            if (it.hasFrame) {
                runCatching {
                    it.surfaceTexture.updateTexImage()
                    it.surfaceTexture.getTransformMatrix(it.matrix)
                }
            }
        }
        if (cameraHasFrame) {
            cameraSurfaceTexture?.let { st ->
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(cameraMatrix)
                }
            }
        }
        subtitleRenderer?.consumeBitmapIfDirty()?.let { bmp ->
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, subtitleTexId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        }

        if (previewEglSurface != EGL14.EGL_NO_SURFACE && previewSurface?.isValid == true) {
            if (EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
                drawScene(
                    targetW = previewWidth,
                    targetH = previewHeight,
                    activeSlot = activeSlot,
                    includeSubtitle = false,
                    pipTopDesignPx = PREVIEW_PIP_TOP,
                )
                EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
            }
        }

        if (encoderEglSurface != EGL14.EGL_NO_SURFACE && encoderSurface?.isValid == true) {
            if (EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)) {
                drawScene(
                    targetW = VIDEO_WIDTH,
                    targetH = VIDEO_HEIGHT,
                    activeSlot = activeSlot,
                    includeSubtitle = true,
                    pipTopDesignPx = PIP_TOP,
                )
                val rawPts = (System.nanoTime() - encoderStartNanos).coerceAtLeast(0L)
                val ptsNs = if (lastEncoderPtsNanos < 0L) {
                    rawPts
                } else {
                    maxOf(rawPts, lastEncoderPtsNanos + MIN_PTS_STEP_NS)
                }
                lastEncoderPtsNanos = ptsNs
                EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, ptsNs)
                EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
                onEncoderFrame?.invoke()
            }
        }
    }

    private fun drawScene(
        targetW: Int,
        targetH: Int,
        activeSlot: DigitalSlot?,
        includeSubtitle: Boolean,
        pipTopDesignPx: Float,
    ) {
        GLES20.glViewport(0, 0, targetW, targetH)
        GLES20.glClearColor(0.06f, 0.09f, 0.14f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_BLEND)

        if (activeSlot != null) {
            val (sx, sy) = centerCropScale(
                srcW = activeSlot.videoWidth,
                srcH = activeSlot.videoHeight,
                dstW = targetW,
                dstH = targetH,
            )
            drawOesQuad(
                texId = activeSlot.texId,
                matrix = activeSlot.matrix,
                cropScaleX = sx,
                cropScaleY = sy,
                boxSizePxX = targetW.toFloat(),
                boxSizePxY = targetH.toFloat(),
                cornerRadiusPx = 0f,
                borderPx = 0f,
            )
        }

        if (cameraHasFrame && cameraSurfaceTexture != null) {
            val scaleX = targetW.toFloat() / VIDEO_WIDTH
            val scaleY = targetH.toFloat() / VIDEO_HEIGHT
            val uniformScale = minOf(scaleX, scaleY)
            val pipX = (PIP_LEFT * scaleX).toInt()
            val pipW = (PIP_WIDTH * uniformScale).toInt().coerceAtLeast(1)
            val pipH = (PIP_HEIGHT * uniformScale).toInt().coerceAtLeast(1)
            val pipY = (targetH - (pipTopDesignPx * scaleY).toInt() - pipH).coerceAtLeast(0)
            GLES20.glViewport(pipX, pipY, pipW, pipH)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            val rotated = cameraRotationDegrees % 180 != 0
            val srcW = if (rotated) cameraHeight else cameraWidth
            val srcH = if (rotated) cameraWidth else cameraHeight
            val (sx, sy) = centerCropScale(srcW, srcH, pipW, pipH)
            drawOesQuad(
                texId = cameraTexId,
                matrix = cameraMatrix,
                cropScaleX = sx,
                cropScaleY = sy,
                boxSizePxX = pipW.toFloat(),
                boxSizePxY = pipH.toFloat(),
                cornerRadiusPx = 24f * uniformScale,
                borderPx = 2.5f * uniformScale,
            )
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        if (includeSubtitle && hasSubtitleContent) {
            val scaleY = targetH.toFloat() / VIDEO_HEIGHT
            val subW = targetW
            val subH = (SubtitleOverlayRenderer.HEIGHT * scaleY).toInt().coerceAtLeast(1)
            val subY = (24f * scaleY).toInt()
            GLES20.glViewport(0, subY, subW, subH)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            drawRgbaQuad(subtitleTexId)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    private fun drawOesQuad(
        texId: Int,
        matrix: FloatArray,
        cropScaleX: Float,
        cropScaleY: Float,
        boxSizePxX: Float,
        boxSizePxY: Float,
        cornerRadiusPx: Float,
        borderPx: Float,
    ) {
        GLES20.glUseProgram(oesProgram)
        val buf = quadBuffer ?: return
        val aPos = GLES20.glGetAttribLocation(oesProgram, "aPosition")
        val aTex = GLES20.glGetAttribLocation(oesProgram, "aTexCoord")
        buf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, buf)

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(oesProgram, "uTexMatrix"), 1, false, matrix, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(oesProgram, "uCropScale"), cropScaleX, cropScaleY)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(oesProgram, "uBoxSize"), boxSizePxX, boxSizePxY)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(oesProgram, "uCornerRadius"), cornerRadiusPx)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(oesProgram, "uBorderWidth"), borderPx)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(oesProgram, "uTexture"), 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
    }

    private fun drawRgbaQuad(texId: Int) {
        GLES20.glUseProgram(rgbaProgram)
        val buf = quadBuffer ?: return
        val aPos = GLES20.glGetAttribLocation(rgbaProgram, "aPosition")
        val aTex = GLES20.glGetAttribLocation(rgbaProgram, "aTexCoord")
        buf.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, buf)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(rgbaProgram, "uTexture"), 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
    }

    private fun destroyPreviewSurface() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && pbufferSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
        }
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
        }
        previewSurface = null
    }

    private fun destroyEncoderSurface() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && pbufferSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
        }
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
        encoderSurface = null
        onEncoderFrame = null
    }

    private fun releaseEgl() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        pbufferSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private fun createTexture(target: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        return GLES20.glCreateProgram().also { program ->
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
        }
    }

    private fun compileShader(type: Int, src: String): Int =
        GLES20.glCreateShader(type).also { shader ->
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
        }

    companion object {
        const val VIDEO_WIDTH = 720
        const val VIDEO_HEIGHT = 1280
        const val FPS = 30
        private const val FRAME_INTERVAL_MS = 33L
        private const val MIN_PTS_STEP_NS = 1_000_000L
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val PIP_LEFT = 28f
        private const val PIP_TOP = 64f
        private const val PREVIEW_PIP_TOP = 128f
        private const val PIP_WIDTH = 188f
        private const val PIP_HEIGHT = 252f

        internal fun centerCropScale(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Pair<Float, Float> {
            if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return 1f to 1f
            val srcRatio = srcW.toFloat() / srcH.toFloat()
            val dstRatio = dstW.toFloat() / dstH.toFloat()
            return if (srcRatio > dstRatio) {
                (dstRatio / srcRatio) to 1f
            } else {
                1f to (srcRatio / dstRatio)
            }
        }

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vScreenUv;
            void main() {
                gl_Position = aPosition;
                vScreenUv = aTexCoord;
            }
        """

        private const val FRAGMENT_OES_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vScreenUv;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;
            uniform vec2 uBoxSize;
            uniform float uCornerRadius;
            uniform float uBorderWidth;

            void main() {
                vec2 cropped = (vScreenUv - 0.5) * uCropScale + 0.5;
                vec2 texCoord = (uTexMatrix * vec4(cropped, 0.0, 1.0)).xy;
                vec4 videoColor = texture2D(uTexture, texCoord);
                if (uCornerRadius <= 0.5) {
                    gl_FragColor = vec4(videoColor.rgb, 1.0);
                    return;
                }
                vec2 pos = vScreenUv * uBoxSize;
                vec2 halfSize = uBoxSize * 0.5;
                vec2 q = abs(pos - halfSize) - (halfSize - vec2(uCornerRadius));
                float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uCornerRadius;
                float alpha = 1.0 - smoothstep(-1.0, 1.0, dist);
                if (alpha <= 0.01) discard;
                float borderMask = (1.0 - smoothstep(-uBorderWidth - 1.0, -uBorderWidth + 1.0, dist));
                vec3 finalRgb = mix(vec3(0.92, 0.95, 0.99), videoColor.rgb, borderMask);
                gl_FragColor = vec4(finalRgb, alpha);
            }
        """

        private const val FRAGMENT_RGBA_SHADER = """
            precision mediump float;
            varying vec2 vScreenUv;
            uniform sampler2D uTexture;
            void main() {
                vec2 uv = vec2(vScreenUv.x, 1.0 - vScreenUv.y);
                gl_FragColor = texture2D(uTexture, uv);
            }
        """
    }
}
