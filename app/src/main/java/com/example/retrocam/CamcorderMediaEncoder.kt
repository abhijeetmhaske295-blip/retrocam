package com.example.retrocam

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Random

class CamcorderMediaEncoder(
    private val context: Context,
    private val width: Int = 1280,
    private val height: Int = 720,
    private val bitRate: Int = 4_000_000
) {
    companion object {
        private const val TAG = "CamcorderMediaEncoder"
        private const val MIME_VIDEO = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val MIME_AUDIO = MediaFormat.MIMETYPE_AUDIO_AAC
        private const val SAMPLE_RATE = 44100
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_STEREO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var encoderInputSurface: Surface? = null
    private var mediaMuxer: MediaMuxer? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var isMuxerStarted = false

    private var audioRecord: AudioRecord? = null
    private var isRecording = false

    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    private var outputFile: File? = null

    val inputSurface: Surface
        get() = encoderInputSurface ?: throw IllegalStateException("Encoder not prepared")

    fun prepare() {
        // Output File
        val tempDir = context.cacheDir
        outputFile = File(tempDir, "retrocam_${System.currentTimeMillis()}.mp4")

        // 1. Setup Video Codec
        val videoFormat = MediaFormat.createVideoFormat(MIME_VIDEO, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        videoCodec = MediaCodec.createEncoderByType(MIME_VIDEO).apply {
            configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderInputSurface = createInputSurface()
        }

        // 2. Setup Audio Codec
        val audioFormat = MediaFormat.createAudioFormat(MIME_AUDIO, SAMPLE_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        audioCodec = MediaCodec.createEncoderByType(MIME_AUDIO).apply {
            configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        // 3. Setup MediaMuxer
        mediaMuxer = MediaMuxer(outputFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        videoTrackIndex = -1
        audioTrackIndex = -1
        isMuxerStarted = false
    }

    fun start() {
        videoCodec?.start()
        audioCodec?.start()

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = (minBufferSize * 2).coerceAtLeast(4096)
        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
        } else {
            audioRecord?.startRecording()
        }

        isRecording = true

        videoThread = Thread({ drainVideoEncoder() }, "VideoEncoderThread").apply { start() }
        audioThread = Thread({ recordAndEncodeAudio() }, "AudioEncoderThread").apply { start() }
    }

    fun stop(): Uri? {
        isRecording = false

        // Signal video encoder EOS
        try {
            videoCodec?.signalEndOfInputStream()
        } catch (e: Exception) {
            Log.e(TAG, "Error signaling video EOS", e)
        }

        // Wait for threads
        try {
            videoThread?.join(2000)
            audioThread?.join(2000)
        } catch (e: InterruptedException) {
            Log.e(TAG, "Thread join interrupted", e)
        }

        // Stop AudioRecord
        try {
            audioRecord?.stop()
            audioRecord?.release()
            audioRecord = null
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping AudioRecord", e)
        }

        // Stop Codecs
        try {
            videoCodec?.stop()
            videoCodec?.release()
            videoCodec = null

            audioCodec?.stop()
            audioCodec?.release()
            audioCodec = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing codecs", e)
        }

        // Stop Muxer
        synchronized(this) {
            if (isMuxerStarted) {
                try {
                    mediaMuxer?.stop()
                    mediaMuxer?.release()
                } catch (e: Exception) {
                    Log.e(TAG, "Error stopping MediaMuxer", e)
                }
                isMuxerStarted = false
            }
            mediaMuxer = null
        }

        // Save to MediaStore
        return outputFile?.let { saveToGallery(context, it) }
    }

    private fun drainVideoEncoder() {
        val codec = videoCodec ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (true) {
            val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
            if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!isRecording) break
            } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(this) {
                    if (isMuxerStarted) {
                        Log.e(TAG, "Video format changed after muxer started")
                    } else {
                        val newFormat = codec.outputFormat
                        videoTrackIndex = mediaMuxer?.addTrack(newFormat) ?: -1
                        checkStartMuxer()
                    }
                }
            } else if (outputBufferIndex >= 0) {
                val encodedData = codec.getOutputBuffer(outputBufferIndex)
                if (encodedData != null) {
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        bufferInfo.size = 0
                    }
                    if (bufferInfo.size != 0) {
                        synchronized(this) {
                            if (isMuxerStarted && videoTrackIndex >= 0) {
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                mediaMuxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outputBufferIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        break
                    }
                }
            }
        }
    }

    private fun recordAndEncodeAudio() {
        val codec = audioCodec ?: return
        val record = audioRecord ?: return
        val audioBufferInfo = MediaCodec.BufferInfo()

        val pcmBuffer = ShortArray(2048)
        val random = Random()
        var prevLeft = 0f
        var prevRight = 0f
        val alpha = 0.4f // Low-pass filter coefficient (~4kHz cutoff)
        var presentationTimeUs = 0L

        while (isRecording) {
            val readSize = record.read(pcmBuffer, 0, pcmBuffer.size)
            if (readSize > 0) {
                // Apply Camcorder Audio Effects (Low-pass, hiss, narrow stereo)
                for (i in 0 until readSize step 2) {
                    var l = pcmBuffer[i].toFloat()
                    var r = if (i + 1 < readSize) pcmBuffer[i + 1].toFloat() else l

                    // 1. Narrow stereo (blend channels)
                    val narrowL = 0.75f * l + 0.25f * r
                    val narrowR = 0.75f * r + 0.25f * l

                    // 2. Low-pass filter (RC low-pass)
                    prevLeft = prevLeft + alpha * (narrowL - prevLeft)
                    prevRight = prevRight + alpha * (narrowR - prevRight)

                    // 3. Faint tape hiss
                    val hissL = (random.nextInt(300) - 150).toFloat()
                    val hissR = (random.nextInt(300) - 150).toFloat()

                    pcmBuffer[i] = (prevLeft + hissL).coerceIn(-32768f, 32767f).toInt().toShort()
                    if (i + 1 < readSize) {
                        pcmBuffer[i + 1] = (prevRight + hissR).coerceIn(-32768f, 32767f).toInt().toShort()
                    }
                }

                // Feed PCM to Audio Codec
                val inputBufferIndex = codec.dequeueInputBuffer(10_000L)
                if (inputBufferIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputBufferIndex)
                    if (inputBuffer != null) {
                        inputBuffer.clear()
                        val byteBuffer = ByteBuffer.allocate(readSize * 2)
                        byteBuffer.asShortBuffer().put(pcmBuffer, 0, readSize)
                        inputBuffer.put(byteBuffer)

                        presentationTimeUs = System.nanoTime() / 1000L
                        codec.queueInputBuffer(inputBufferIndex, 0, readSize * 2, presentationTimeUs, 0)
                    }
                }
            }

            // Drain Audio Codec Output
            while (true) {
                val outputBufferIndex = codec.dequeueOutputBuffer(audioBufferInfo, 0L)
                if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break
                } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(this) {
                        if (!isMuxerStarted) {
                            val newFormat = codec.outputFormat
                            audioTrackIndex = mediaMuxer?.addTrack(newFormat) ?: -1
                            checkStartMuxer()
                        }
                    }
                } else if (outputBufferIndex >= 0) {
                    val encodedData = codec.getOutputBuffer(outputBufferIndex)
                    if (encodedData != null && audioBufferInfo.size > 0) {
                        synchronized(this) {
                            if (isMuxerStarted && audioTrackIndex >= 0) {
                                encodedData.position(audioBufferInfo.offset)
                                encodedData.limit(audioBufferInfo.offset + audioBufferInfo.size)
                                mediaMuxer?.writeSampleData(audioTrackIndex, encodedData, audioBufferInfo)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outputBufferIndex, false)
                }
            }
        }
    }

    private fun checkStartMuxer() {
        if (!isMuxerStarted && videoTrackIndex >= 0 && audioTrackIndex >= 0) {
            mediaMuxer?.start()
            isMuxerStarted = true
            Log.d(TAG, "MediaMuxer started with video and audio tracks")
        }
    }

    private fun saveToGallery(context: Context, file: File): Uri? {
        val fileName = "RetroCam_${System.currentTimeMillis()}.mp4"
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
            Log.d(TAG, "Video saved successfully to MediaStore: $itemUri")
            file.delete()
            return itemUri
        } catch (e: IOException) {
            Log.e(TAG, "Error saving video to gallery", e)
            return null
        }
    }
}
