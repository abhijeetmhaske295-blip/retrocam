package com.example.retrocam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class OsdOverlay(private val context: Context) {
    private val width = 1280
    private val height = 720
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 36f
        color = Color.WHITE
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = 36f
        color = Color.parseColor("#99000000")
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var program = 0
    private var osdTextureId = 0
    private var positionHandle = 0
    private var texCoordHandle = 0
    private var textureUniformHandle = 0

    private val vertexBuffer: FloatBuffer
    private val texBuffer: FloatBuffer

    private val quadPositions = floatArrayOf(
        -1.0f,  1.0f, // Top-Left
        -1.0f, -1.0f, // Bottom-Left
         1.0f,  1.0f, // Top-Right
         1.0f, -1.0f  // Bottom-Right
    )
    private val quadTexCoords = floatArrayOf(
        0.0f, 0.0f, // Top-Left
        0.0f, 1.0f, // Bottom-Left
        1.0f, 0.0f, // Top-Right
        1.0f, 1.0f  // Bottom-Right
    )

    private val dateFormat = SimpleDateFormat("d MMM yyyy  h:mm:ss a", Locale.US)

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
    }

    fun initGl() {
        val vertexShaderSource = ShaderUtil.loadRawShaderString(context, R.raw.osd_vertex)
        val fragmentShaderSource = ShaderUtil.loadRawShaderString(context, R.raw.osd_fragment)
        program = ShaderUtil.createProgram(vertexShaderSource, fragmentShaderSource)

        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        texCoordHandle = GLES20.glGetAttribLocation(program, "aTextureCoord")
        textureUniformHandle = GLES20.glGetUniformLocation(program, "uTexture")

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        osdTextureId = textures[0]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, osdTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    fun updateAndDraw(
        isRecording: Boolean,
        batteryPercent: Int,
        zoomRatio: Float,
        maxZoom: Float,
        showZoomBar: Boolean,
        isTimestampOrange: Boolean
    ) {
        // Clear canvas with transparency
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val margin = 50f

        // Top Left: REC / STBY
        val recTextSize = 40f
        textPaint.textSize = recTextSize
        shadowPaint.textSize = recTextSize

        if (isRecording) {
            val isBlinkOn = (System.currentTimeMillis() / 500) % 2 == 0L
            if (isBlinkOn) {
                // Red dot + REC
                shadowPaint.color = Color.parseColor("#99000000")
                canvas.drawText("● REC", margin + 3f, margin + recTextSize + 3f, shadowPaint)
                textPaint.color = Color.RED
                canvas.drawText("● REC", margin, margin + recTextSize, textPaint)
            }
        } else {
            shadowPaint.color = Color.parseColor("#99000000")
            canvas.drawText("STBY", margin + 3f, margin + recTextSize + 3f, shadowPaint)
            textPaint.color = Color.GREEN
            canvas.drawText("STBY", margin, margin + recTextSize, textPaint)
        }

        // Top Right: Battery & Remaining Time [60min]
        val batTextSize = 34f
        textPaint.textSize = batTextSize
        shadowPaint.textSize = batTextSize
        val batStr = "[$batteryPercent%  60min]"
        val batWidth = textPaint.measureText(batStr)
        val batX = width - margin - batWidth
        val batY = margin + batTextSize

        shadowPaint.color = Color.parseColor("#99000000")
        canvas.drawText(batStr, batX + 3f, batY + 3f, shadowPaint)
        textPaint.color = Color.WHITE
        canvas.drawText(batStr, batX, batY, textPaint)

        // Bottom: Date and Time stamp (e.g. 3 DEC 2026  2:32:10 PM)
        val dateTextSize = 36f
        textPaint.textSize = dateTextSize
        shadowPaint.textSize = dateTextSize
        val dateStr = dateFormat.format(Date()).uppercase(Locale.US)
        val dateY = height - margin

        val mainColor = if (isTimestampOrange) Color.parseColor("#FF8C00") else Color.WHITE
        shadowPaint.color = Color.parseColor("#CC000000")
        canvas.drawText(dateStr, margin + 3f, dateY + 3f, shadowPaint)
        textPaint.color = mainColor
        canvas.drawText(dateStr, margin, dateY, textPaint)

        // Zoom Bar: W [ ▮▮▮░░ ] T
        if (showZoomBar) {
            val barWidth = 300f
            val barHeight = 24f
            val barX = (width - barWidth) / 2f
            val barY = height - margin - 60f

            textPaint.textSize = 28f
            shadowPaint.textSize = 28f
            textPaint.color = Color.WHITE

            canvas.drawText("W", barX - 35f, barY + 20f, shadowPaint)
            canvas.drawText("W", barX - 38f, barY + 18f, textPaint)
            canvas.drawText("T", barX + barWidth + 15f, barY + 20f, shadowPaint)
            canvas.drawText("T", barX + barWidth + 12f, barY + 18f, textPaint)

            // Outline rect
            barPaint.style = Paint.Style.STROKE
            barPaint.strokeWidth = 3f
            barPaint.color = Color.WHITE
            val rect = RectF(barX, barY, barX + barWidth, barY + barHeight)
            canvas.drawRect(rect, barPaint)

            // Filled progress
            val normalizedZoom = ((zoomRatio - 1.0f) / (maxZoom - 1.0f)).coerceIn(0.0f, 1.0f)
            val fillWidth = barWidth * normalizedZoom
            barPaint.style = Paint.Style.FILL
            barPaint.color = Color.WHITE
            val fillRect = RectF(barX, barY, barX + fillWidth, barY + barHeight)
            canvas.drawRect(fillRect, barPaint)
        }

        // Upload Bitmap to GL texture
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, osdTextureId)
        GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)

        // Draw OSD quad with alpha blending
        GLES20.glUseProgram(program)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, osdTextureId)
        GLES20.glUniform1i(textureUniformHandle, 0)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(texCoordHandle)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    fun release() {
        if (osdTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(osdTextureId), 0)
            osdTextureId = 0
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program)
            program = 0
        }
    }
}
