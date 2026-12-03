package com.example.retrocam

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.Log
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.TimeUnit

class CameraManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    companion object {
        private const val TAG = "CameraManager"
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var currentRotation: Int = Surface.ROTATION_90

    var lensFacing: Int = CameraSelector.LENS_FACING_BACK
        private set

    var isTorchEnabled: Boolean = false
        private set

    fun startCamera(surfaceTexture: SurfaceTexture, displayRotation: Int, onCameraReady: (Camera) -> Unit) {
        this.surfaceTexture = surfaceTexture
        this.currentRotation = displayRotation
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                bindCameraUseCases(onCameraReady)
            } catch (e: Exception) {
                Log.e(TAG, "Error starting CameraX", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindCameraUseCases(onCameraReady: (Camera) -> Unit) {
        val provider = cameraProvider ?: return
        val st = surfaceTexture ?: return

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        @Suppress("DEPRECATION")
        val previewUseCase = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_16_9)
            .setTargetRotation(currentRotation)
            .build()

        val executor = ContextCompat.getMainExecutor(context)
        previewUseCase.setSurfaceProvider(executor) { request ->
            st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val surface = Surface(st)
            request.provideSurface(surface, executor) {
                surface.release()
            }
        }

        try {
            provider.unbindAll()
            val boundCamera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, previewUseCase)
            camera = boundCamera
            preview = previewUseCase
            boundCamera.let { onCameraReady(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Use case binding failed", e)
        }
    }

    fun updateTargetRotation(rotation: Int) {
        if (currentRotation != rotation) {
            currentRotation = rotation
            preview?.targetRotation = rotation
        }
    }

    fun switchCamera(onCameraReady: (Camera) -> Unit) {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        isTorchEnabled = false
        bindCameraUseCases(onCameraReady)
    }

    fun toggleTorch(enable: Boolean) {
        if (lensFacing == CameraSelector.LENS_FACING_BACK && camera?.cameraInfo?.hasFlashUnit() == true) {
            isTorchEnabled = enable
            camera?.cameraControl?.enableTorch(enable)
        }
    }

    fun setZoomRatio(zoomRatio: Float) {
        camera?.cameraControl?.setZoomRatio(zoomRatio)
    }

    fun tapToFocus(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        val cam = camera ?: return
        val factory: MeteringPointFactory = SurfaceOrientedMeteringPointFactory(
            viewWidth.toFloat(),
            viewHeight.toFloat()
        )
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }
}
