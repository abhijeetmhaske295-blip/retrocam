package com.example.retrocam

import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer

object MultiFormatVideoProcessor {
    private const val TAG = "MultiFormatProcessor"

    suspend fun processMultiFormatRecording(
        context: Context,
        masterFile: File,
        isLandscape: Boolean,
        onProgress: (String) -> Unit
    ): List<Uri> = withContext(Dispatchers.IO) {
        val resultUris = mutableListOf<Uri>()

        try {
            // 1. Save 16:9 Widescreen Master Video
            onProgress("Saving 16:9 Widescreen video...")
            val masterUri = saveFileToGallery(context, masterFile, "RetroCam_16x9_${System.currentTimeMillis()}.mp4")
            masterUri?.let { resultUris.add(it) }

            // 2. Generate 4:3 Classic Video
            onProgress("Processing 4:3 Classic video...")
            val file43 = File(context.cacheDir, "retrocam_4x3_${System.currentTimeMillis()}.mp4")
            val (w43, h43) = CamcorderAspectRatio.RATIO_4_3.getDimensions(isLandscape)
            val success43 = cropAndTranscode(masterFile, file43, w43, h43, 4f / 3f)
            if (success43) {
                saveFileToGallery(context, file43, "RetroCam_4x3_${System.currentTimeMillis()}.mp4")?.let {
                    resultUris.add(it)
                }
                file43.delete()
            }

            // 3. Generate 1:1 Square Video
            onProgress("Processing 1:1 Square video...")
            val file11 = File(context.cacheDir, "retrocam_1x1_${System.currentTimeMillis()}.mp4")
            val (w11, h11) = CamcorderAspectRatio.RATIO_1_1.getDimensions(isLandscape)
            val success11 = cropAndTranscode(masterFile, file11, w11, h11, 1f / 1f)
            if (success11) {
                saveFileToGallery(context, file11, "RetroCam_1x1_${System.currentTimeMillis()}.mp4")?.let {
                    resultUris.add(it)
                }
                file11.delete()
            }

            masterFile.delete()
        } catch (e: Exception) {
            Log.e(TAG, "Error processing multi-format videos", e)
        }

        return@withContext resultUris
    }

    private fun cropAndTranscode(
        sourceFile: File,
        outputFile: File,
        targetWidth: Int,
        targetHeight: Int,
        targetRatio: Float
    ): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var surfaceTexture: SurfaceTexture? = null

        try {
            extractor.setDataSource(sourceFile.absolutePath)

            var videoTrackIndex = -1
            var audioTrackIndex = -1
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = format
                } else if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                }
            }

            if (videoTrackIndex < 0 || videoFormat == null) return false

            val sourceWidth = videoFormat.getInteger(MediaFormat.KEY_WIDTH)
            val sourceHeight = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val sourceRatio = sourceWidth.toFloat() / sourceHeight.toFloat()

            // Calculate center crop offsets
            var cropX = 0f
            var cropY = 0f
            if (sourceRatio > targetRatio) {
                val targetNormWidth = targetRatio / sourceRatio
                cropX = (1.0f - targetNormWidth) / 2.0f
            } else {
                val targetNormHeight = sourceRatio / targetRatio
                cropY = (1.0f - targetNormHeight) / 2.0f
            }

            // Setup Encoder
            val outFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, targetWidth, targetHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val encoderSurface = encoder.createInputSurface()
            encoder.start()

            // Setup EGL Context
            val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            EGL14.eglInitialize(eglDisplay, null, 0, null, 0)
            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)
            val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

            val encoderEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)

            // Setup Texture & Decoder
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            val texID = textures[0]
            val st = SurfaceTexture(texID)
            surfaceTexture = st
            val decoderSurface = Surface(st)

            val videoMime = videoFormat.getString(MediaFormat.KEY_MIME) ?: MediaFormat.MIMETYPE_VIDEO_AVC
            decoder = MediaCodec.createDecoderByType(videoMime).apply {
                configure(videoFormat, decoderSurface, null, 0)
                start()
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1

            if (audioTrackIndex >= 0 && audioFormat != null) {
                muxerAudioTrack = muxer.addTrack(audioFormat)
            }

            // Simple OES Shader for Center-Cropped Transcoding Pass
            val vertShader = """
                attribute vec4 aPosition;
                attribute vec2 aTexCoord;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = aPosition;
                    vTexCoord = aTexCoord;
                }
            """.trimIndent()

            val fragShader = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTexCoord;
                uniform samplerExternalOES uTexture;
                void main() {
                    gl_FragColor = texture2D(uTexture, vTexCoord);
                }
            """.trimIndent()

            val program = ShaderUtil.createProgram(vertShader, fragShader)
            val aPosHandle = GLES20.glGetAttribLocation(program, "aPosition")
            val aTexHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
            val uTexHandle = GLES20.glGetUniformLocation(program, "uTexture")

            val quadTexCoords = floatArrayOf(
                cropX, 1.0f - cropY,
                cropX, cropY,
                1.0f - cropX, 1.0f - cropY,
                1.0f - cropX, cropY
            )
            val quadPositions = floatArrayOf(
                -1.0f,  1.0f,
                -1.0f, -1.0f,
                 1.0f,  1.0f,
                 1.0f, -1.0f
            )

            val vBuffer = ByteBuffer.allocateDirect(16 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().put(quadPositions).apply { position(0) }
            val tBuffer = ByteBuffer.allocateDirect(16 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().put(quadTexCoords).apply { position(0) }

            extractor.selectTrack(videoTrackIndex)
            val bufferInfo = MediaCodec.BufferInfo()
            val encBufferInfo = MediaCodec.BufferInfo()
            var isInputEOS = false
            var isOutputEOS = false
            var isMuxerStarted = false

            // 1. Process Video
            while (!isOutputEOS) {
                if (!isInputEOS) {
                    val inputBufIdx = decoder.dequeueInputBuffer(10_000L)
                    if (inputBufIdx >= 0) {
                        val inputBuf = decoder.getInputBuffer(inputBufIdx)
                        if (inputBuf != null) {
                            val sampleSize = extractor.readSampleData(inputBuf, 0)
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(inputBufIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                isInputEOS = true
                            } else {
                                val pts = extractor.sampleTime
                                decoder.queueInputBuffer(inputBufIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outBufIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outBufIdx >= 0) {
                    val render = bufferInfo.size != 0
                    decoder.releaseOutputBuffer(outBufIdx, render)
                    if (render) {
                        st.updateTexImage()

                        GLES20.glViewport(0, 0, targetWidth, targetHeight)
                        GLES20.glClearColor(0f, 0f, 0f, 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

                        GLES20.glUseProgram(program)
                        GLES20.glEnableVertexAttribArray(aPosHandle)
                        GLES20.glVertexAttribPointer(aPosHandle, 2, GLES20.GL_FLOAT, false, 0, vBuffer)

                        GLES20.glEnableVertexAttribArray(aTexHandle)
                        GLES20.glVertexAttribPointer(aTexHandle, 2, GLES20.GL_FLOAT, false, 0, tBuffer)

                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                        GLES20.glBindTexture(36197, texID)
                        GLES20.glUniform1i(uTexHandle, 0)

                        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                        EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, bufferInfo.presentationTimeUs * 1000L)
                        EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
                    }
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encoder.signalEndOfInputStream()
                    }
                }

                // Drain Encoder
                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encBufferInfo, 0L)
                    if (encIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break
                    } else if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!isMuxerStarted) {
                            muxerVideoTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            isMuxerStarted = true
                        }
                    } else if (encIdx >= 0) {
                        val encodedData = encoder.getOutputBuffer(encIdx)
                        if (encodedData != null && encBufferInfo.size > 0 && isMuxerStarted) {
                            encodedData.position(encBufferInfo.offset)
                            encodedData.limit(encBufferInfo.offset + encBufferInfo.size)
                            muxer.writeSampleData(muxerVideoTrack, encodedData, encBufferInfo)
                        }
                        encoder.releaseOutputBuffer(encIdx, false)
                        if ((encBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            isOutputEOS = true
                            break
                        }
                    }
                }
            }

            // 2. Copy Audio Track
            if (audioTrackIndex >= 0 && muxerAudioTrack >= 0 && isMuxerStarted) {
                extractor.unselectTrack(videoTrackIndex)
                extractor.selectTrack(audioTrackIndex)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

                val audioBuf = ByteBuffer.allocate(64 * 1024)
                val audioBufferInfo = MediaCodec.BufferInfo()

                while (true) {
                    val sampleSize = extractor.readSampleData(audioBuf, 0)
                    if (sampleSize < 0) break

                    val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    audioBufferInfo.set(0, sampleSize, extractor.sampleTime, flags)

                    muxer.writeSampleData(muxerAudioTrack, audioBuf, audioBufferInfo)
                    extractor.advance()
                }
            }

            // Cleanup GL & Codecs
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)

            st.release()
            decoder.stop()
            decoder.release()
            encoder.stop()
            encoder.release()
            muxer.stop()
            muxer.release()
            extractor.release()

            return true
        } catch (e: Exception) {
            Log.e(TAG, "Transcode error", e)
            try { surfaceTexture?.release() } catch (_: Exception) {}
            try { decoder?.release() } catch (_: Exception) {}
            try { encoder?.release() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
            return false
        }
    }

    private fun saveFileToGallery(context: Context, file: File, fileName: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/RetroCam")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val itemUri = resolver.insert(collection, values) ?: return null

        try {
            resolver.openOutputStream(itemUri)?.use { outputStream ->
                FileInputStream(file).use { inputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
            }
            return itemUri
        } catch (e: IOException) {
            Log.e(TAG, "Error saving file to gallery", e)
            return null
        }
    }
}
