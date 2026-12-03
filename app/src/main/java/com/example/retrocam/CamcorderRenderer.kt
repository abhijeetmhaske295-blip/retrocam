package com.example.retrocam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import javax.microedition.khronos.opengles.GL10

class CamcorderRenderer(
    private val context: Context,
    private val glSurfaceView: GLSurfaceView,
    private val onSurfaceTextureReady: (SurfaceTexture) -> Unit
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    companion object {
        private const val TAG = "CamcorderRenderer"
        private const val FBO_WIDTH = 720
        private const val FBO_HEIGHT = 404
    }

    private var cameraProgram = 0
    private var screenProgram = 0

    private var aPositionHandle = 0
    private var aTexCoordHandle = 0
    private var uTexMatrixHandle = 0
    private var uTextureHandle = 0
    private var uPresetHandle = 0
    private var uTimeHandle = 0
    private var uResolutionHandle = 0
    private var uChromaBleedHandle = 0
    private var uSharpenHandle = 0
    private var uSaturationHandle = 0
    private var uWarmthHandle = 0
    private var uChromaNoiseHandle = 0
    private var uInterlaceHandle = 0
    private var uBlockinessHandle = 0
    private var uTrackingHandle = 0
    private var uWobbleHandle = 0
    private var uExposureHandle = 0

    private var screenPosHandle = 0
    private var screenTexCoordHandle = 0
    private var screenTextureHandle = 0

    private var cameraTextureId = 0
    private var surfaceTexture: SurfaceTexture? = null

    private val fboId = IntArray(1)
    private val fboTextureId = IntArray(1)

    private var screenWidth = 1280
    private var screenHeight = 720

    private val stMatrix = FloatArray(16)
    private val startTimeMs = System.currentTimeMillis()

    private var currentPreset = CamcorderPreset.SONY_SX60
    var currentAspectRatio = CamcorderAspectRatio.RATIO_16_9

    private var currentExposure = 1.0f
    private var targetExposure = 1.0f

    var zoomRatio = 1.0f
    var maxZoom = 4.0f
    var showZoomBar = false
    private var zoomBarHideTimeMs = 0L
    var batteryPercent = 85

    @Volatile
    private var photoCaptureCallback: ((Bitmap) -> Unit)? = null

    @Volatile
    private var isRecording = false
    private var encoderInputSurface: Surface? = null
    private var videoWidth = 1280
    private var videoHeight = 720

    // Native EGL10 references for GLSurfaceView thread compatibility
    private var egl10: EGL10? = null
    private var eglDisplay10: EGLDisplay = EGL10.EGL_NO_DISPLAY
    private var eglContext10: EGLContext = EGL10.EGL_NO_CONTEXT
    private var eglConfig10: EGLConfig? = null
    private var screenEglSurface10: EGLSurface = EGL10.EGL_NO_SURFACE
    private var encoderEglSurface10: EGLSurface = EGL10.EGL_NO_SURFACE

    private val osdOverlay = OsdOverlay(context)

    private val vertexBuffer: FloatBuffer
    private val texBuffer: FloatBuffer
    private val screenTexBuffer: FloatBuffer

    private val quadPositions = floatArrayOf(
        -1.0f,  1.0f, // Top-Left
        -1.0f, -1.0f, // Bottom-Left
         1.0f,  1.0f, // Top-Right
         1.0f, -1.0f  // Bottom-Right
    )

    private val quadTexCoords = floatArrayOf(
        0.0f, 1.0f, // Top-Left
        0.0f, 0.0f, // Bottom-Left
        1.0f, 1.0f, // Top-Right
        1.0f, 0.0f  // Bottom-Right
    )

    private val screenQuadTexCoords = floatArrayOf(
        0.0f, 1.0f, // Top-Left
        0.0f, 0.0f, // Bottom-Left
        1.0f, 1.0f, // Top-Right
        1.0f, 0.0f  // Bottom-Right
    )

    init {
        vertexBuffer = ByteBuffer.allocateDirect(quadPositions.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(quadPositions)
        vertexBuffer.position(0)

        texBuffer = ByteBuffer.allocateDirect(quadTexCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(quadTexCoords)
        texBuffer.position(0)

        screenTexBuffer = ByteBuffer.allocateDirect(screenQuadTexCoords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(screenQuadTexCoords)
        screenTexBuffer.position(0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val egl = EGLContext.getEGL() as EGL10
        egl10 = egl
        eglDisplay10 = egl.eglGetCurrentDisplay()
        eglContext10 = egl.eglGetCurrentContext()
        eglConfig10 = config

        val cameraVertexSrc = ShaderUtil.loadRawShaderString(context, R.raw.vertex)
        val cameraFragSrc = ShaderUtil.loadRawShaderString(context, R.raw.fragment)
        cameraProgram = ShaderUtil.createProgram(cameraVertexSrc, cameraFragSrc)

        aPositionHandle = GLES20.glGetAttribLocation(cameraProgram, "aPosition")
        aTexCoordHandle = GLES20.glGetAttribLocation(cameraProgram, "aTextureCoord")
        uTexMatrixHandle = GLES20.glGetUniformLocation(cameraProgram, "uTexMatrix")
        uTextureHandle = GLES20.glGetUniformLocation(cameraProgram, "uTexture")
        uPresetHandle = GLES20.glGetUniformLocation(cameraProgram, "uPreset")
        uTimeHandle = GLES20.glGetUniformLocation(cameraProgram, "uTime")
        uResolutionHandle = GLES20.glGetUniformLocation(cameraProgram, "uResolution")
        uChromaBleedHandle = GLES20.glGetUniformLocation(cameraProgram, "uChromaBleed")
        uSharpenHandle = GLES20.glGetUniformLocation(cameraProgram, "uSharpen")
        uSaturationHandle = GLES20.glGetUniformLocation(cameraProgram, "uSaturation")
        uWarmthHandle = GLES20.glGetUniformLocation(cameraProgram, "uWarmth")
        uChromaNoiseHandle = GLES20.glGetUniformLocation(cameraProgram, "uChromaNoise")
        uInterlaceHandle = GLES20.glGetUniformLocation(cameraProgram, "uInterlace")
        uBlockinessHandle = GLES20.glGetUniformLocation(cameraProgram, "uBlockiness")
        uTrackingHandle = GLES20.glGetUniformLocation(cameraProgram, "uTracking")
        uWobbleHandle = GLES20.glGetUniformLocation(cameraProgram, "uWobble")
        uExposureHandle = GLES20.glGetUniformLocation(cameraProgram, "uExposure")

        val osdVertexSrc = ShaderUtil.loadRawShaderString(context, R.raw.osd_vertex)
        val osdFragSrc = ShaderUtil.loadRawShaderString(context, R.raw.osd_fragment)
        screenProgram = ShaderUtil.createProgram(osdVertexSrc, osdFragSrc)

        screenPosHandle = GLES20.glGetAttribLocation(screenProgram, "aPosition")
        screenTexCoordHandle = GLES20.glGetAttribLocation(screenProgram, "aTextureCoord")
        screenTextureHandle = GLES20.glGetUniformLocation(screenProgram, "uTexture")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        cameraTextureId = textures[0]
        GLES20.glBindTexture(36197, cameraTextureId)
        GLES20.glTexParameteri(36197, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(36197, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(36197, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(36197, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surfaceTexture = SurfaceTexture(cameraTextureId).apply {
            setOnFrameAvailableListener(this@CamcorderRenderer)
        }
        onSurfaceTextureReady(surfaceTexture!!)

        GLES20.glGenFramebuffers(1, fboId, 0)
        GLES20.glGenTextures(1, fboTextureId, 0)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTextureId[0])
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
            FBO_WIDTH, FBO_HEIGHT, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, fboTextureId[0], 0
        )
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        osdOverlay.initGl()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenWidth = width
        screenHeight = height
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        st.updateTexImage()
        st.getTransformMatrix(stMatrix)

        val currentTimeSec = (System.currentTimeMillis() - startTimeMs) / 1000.0f
        currentExposure += (targetExposure - currentExposure) * 0.03f

        if (showZoomBar && System.currentTimeMillis() > zoomBarHideTimeMs) {
            showZoomBar = false
        }

        // Pass 1: Render Camera OES -> 720x404 FBO
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId[0])
        GLES20.glViewport(0, 0, FBO_WIDTH, FBO_HEIGHT)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(cameraProgram)

        GLES20.glEnableVertexAttribArray(aPositionHandle)
        GLES20.glVertexAttribPointer(aPositionHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        GLES20.glEnableVertexAttribArray(aTexCoordHandle)
        GLES20.glVertexAttribPointer(aTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texBuffer)

        GLES20.glUniformMatrix4fv(uTexMatrixHandle, 1, false, stMatrix, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(36197, cameraTextureId)
        GLES20.glUniform1i(uTextureHandle, 0)

        val cfg = currentPreset.config
        GLES20.glUniform1i(uPresetHandle, cfg.presetId)
        GLES20.glUniform1f(uTimeHandle, currentTimeSec)
        GLES20.glUniform2f(uResolutionHandle, FBO_WIDTH.toFloat(), FBO_HEIGHT.toFloat())
        GLES20.glUniform1f(uChromaBleedHandle, cfg.chromaBleed)
        GLES20.glUniform1f(uSharpenHandle, cfg.sharpen)
        GLES20.glUniform1f(uSaturationHandle, cfg.saturation)
        GLES20.glUniform1f(uWarmthHandle, cfg.warmth)
        GLES20.glUniform1f(uChromaNoiseHandle, cfg.chromaNoise)
        GLES20.glUniform1f(uInterlaceHandle, cfg.interlace)
        GLES20.glUniform1f(uBlockinessHandle, cfg.blockiness)
        GLES20.glUniform1f(uTrackingHandle, cfg.tracking)
        GLES20.glUniform1f(uWobbleHandle, cfg.wobble)
        GLES20.glUniform1f(uExposureHandle, currentExposure)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        // Pass 2A: Render FBO -> GLSurfaceView Screen (Formatted to active aspect ratio)
        renderFboAndOsd(screenWidth, screenHeight)

        // Check if Photo Capture request is pending
        val cb = photoCaptureCallback
        if (cb != null) {
            photoCaptureCallback = null

            val targetRatio = currentAspectRatio.widthRatio / currentAspectRatio.heightRatio
            val viewRatio = screenWidth.toFloat() / screenHeight.toFloat()

            var vpWidth = screenWidth
            var vpHeight = screenHeight
            var vpX = 0
            var vpY = 0

            if (viewRatio > targetRatio) {
                vpWidth = (screenHeight * targetRatio).toInt()
                vpX = (screenWidth - vpWidth) / 2
            } else {
                vpHeight = (screenWidth / targetRatio).toInt()
                vpY = (screenHeight - vpHeight) / 2
            }

            val buffer = ByteBuffer.allocateDirect(vpWidth * vpHeight * 4)
            buffer.order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(vpX, vpY, vpWidth, vpHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)

            val bitmap = Bitmap.createBitmap(vpWidth, vpHeight, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)

            val flipMatrix = Matrix().apply { postScale(1.0f, -1.0f) }
            val flippedBitmap = Bitmap.createBitmap(bitmap, 0, 0, vpWidth, vpHeight, flipMatrix, true)
            bitmap.recycle()

            cb(flippedBitmap)
        }

        // Pass 2B: Render FBO -> Encoder Surface (if recording)
        if (isRecording && encoderInputSurface != null) {
            setupEncoderEglSurfaceIfNeeded()
            val egl = egl10
            val display = eglDisplay10
            val context = eglContext10
            val encoderSurf = encoderEglSurface10
            val screenSurf = screenEglSurface10

            if (egl != null && encoderSurf != EGL10.EGL_NO_SURFACE) {
                if (egl.eglMakeCurrent(display, encoderSurf, encoderSurf, context)) {
                    renderFboAndOsd(videoWidth, videoHeight)
                    egl.eglSwapBuffers(display, encoderSurf)
                    egl.eglMakeCurrent(display, screenSurf, screenSurf, context)
                }
            }
        }
    }

    private fun renderFboAndOsd(width: Int, height: Int) {
        val targetRatio = currentAspectRatio.widthRatio / currentAspectRatio.heightRatio
        val viewRatio = width.toFloat() / height.toFloat()

        var vpWidth = width
        var vpHeight = height
        var vpX = 0
        var vpY = 0

        if (viewRatio > targetRatio) {
            vpWidth = (height * targetRatio).toInt()
            vpX = (width - vpWidth) / 2
        } else {
            vpHeight = (width / targetRatio).toInt()
            vpY = (height - vpHeight) / 2
        }

        // Clear background to black (letterbox/pillarbox bars)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        // Render FBO inside formatted aspect ratio viewport
        GLES20.glViewport(vpX, vpY, vpWidth, vpHeight)

        GLES20.glUseProgram(screenProgram)

        GLES20.glEnableVertexAttribArray(screenPosHandle)
        GLES20.glVertexAttribPointer(screenPosHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        GLES20.glEnableVertexAttribArray(screenTexCoordHandle)
        GLES20.glVertexAttribPointer(screenTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, screenTexBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTextureId[0])
        GLES20.glUniform1i(screenTextureHandle, 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        // Render OSD Overlay
        osdOverlay.updateAndDraw(
            isRecording = isRecording,
            batteryPercent = batteryPercent,
            zoomRatio = zoomRatio,
            maxZoom = maxZoom,
            showZoomBar = showZoomBar,
            isTimestampOrange = currentPreset.config.isTimestampOrange
        )
    }

    private fun setupEncoderEglSurfaceIfNeeded() {
        if (encoderEglSurface10 != EGL10.EGL_NO_SURFACE) return
        val surface = encoderInputSurface ?: return
        val egl = egl10 ?: return
        val display = eglDisplay10
        val config = eglConfig10 ?: return

        screenEglSurface10 = egl.eglGetCurrentSurface(EGL10.EGL_DRAW)
        try {
            encoderEglSurface10 = egl.eglCreateWindowSurface(display, config, surface, null)
            val err = egl.eglGetError()
            if (err != EGL10.EGL_SUCCESS) {
                Log.e(TAG, "eglCreateWindowSurface error: 0x${Integer.toHexString(err)}")
                encoderEglSurface10 = EGL10.EGL_NO_SURFACE
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception creating encoder EGL surface", e)
            encoderEglSurface10 = EGL10.EGL_NO_SURFACE
        }
    }

    override fun onFrameAvailable(st: SurfaceTexture?) {
        glSurfaceView.requestRender()
    }

    fun capturePhoto(onCaptured: (Bitmap) -> Unit) {
        photoCaptureCallback = onCaptured
    }

    fun setPreset(preset: CamcorderPreset) {
        glSurfaceView.queueEvent {
            currentPreset = preset
        }
    }

    fun triggerZoomBar() {
        showZoomBar = true
        zoomBarHideTimeMs = System.currentTimeMillis() + 2000L
    }

    fun startRecording(surface: Surface, width: Int, height: Int) {
        glSurfaceView.queueEvent {
            encoderInputSurface = surface
            videoWidth = width
            videoHeight = height
            isRecording = true
        }
    }

    fun stopRecording() {
        glSurfaceView.queueEvent {
            isRecording = false
            val egl = egl10
            val display = eglDisplay10
            if (egl != null && encoderEglSurface10 != EGL10.EGL_NO_SURFACE) {
                egl.eglDestroySurface(display, encoderEglSurface10)
                encoderEglSurface10 = EGL10.EGL_NO_SURFACE
            }
            encoderInputSurface = null
        }
    }
}
