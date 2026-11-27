package com.mockmate.app.core.video

import android.content.Context
import android.content.pm.PackageManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner

/**
 * 封装 CameraX 前置摄像头 Preview 绑定：仅输出到 GlVideoCompositor 纹理，不直写明文相册。
 * 权限缺失、无前置摄像头或绑定失败时回调告警，绝不崩溃或阻塞语音面试。
 */
class CameraPreviewSource(private val context: Context) {
    private var provider: ProcessCameraProvider? = null
    private var bound = false

    fun bind(
        lifecycleOwner: LifecycleOwner,
        compositor: GlVideoCompositor,
        onStatus: (available: Boolean, issue: String?) -> Unit,
    ) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            onStatus(false, "未授予摄像头权限，将仅显示数字人画面并继续语音问答")
            return
        }
        val executor = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val cameraProvider = future.get()
                provider = cameraProvider
                if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    onStatus(false, "设备未检测到可用前置摄像头")
                    return@addListener
                }
                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider { request -> compositor.provideCameraSurface(request) }
                }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                )
                bound = true
                onStatus(true, null)
            }.onFailure { err ->
                bound = false
                onStatus(false, "前置摄像头启动失败（${err.javaClass.simpleName}），已降级继续面试")
            }
        }, executor)
    }

    fun unbind(compositor: GlVideoCompositor) {
        if (bound) {
            runCatching { provider?.unbindAll() }
            bound = false
        }
        compositor.clearCamera()
    }
}
