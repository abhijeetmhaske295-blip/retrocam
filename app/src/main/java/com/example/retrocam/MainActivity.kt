package com.example.retrocam

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.opengl.GLSurfaceView
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var glSurfaceView: GLSurfaceView
    private lateinit var topBar: LinearLayout
    private lateinit var btnRecord: ImageButton
    private lateinit var btnSwitchCamera: ImageButton
    private lateinit var btnFlash: ImageButton
    private lateinit var btnZoomIn: ImageButton
    private lateinit var btnZoomOut: ImageButton
    private lateinit var tvZoomValue: TextView

    private lateinit var btnPresetSony: Button
    private lateinit var btnPresetVhs: Button
    private lateinit var btnPresetHi8: Button
    private lateinit var btnPresetMiniDv: Button

    private lateinit var btnRatio169: Button
    private lateinit var btnRatio43: Button
    private lateinit var btnRatio11: Button
    private lateinit var btnRatio45: Button
    private lateinit var btnRatio23: Button
    private lateinit var btnMultiRec: Button

    private lateinit var progressOverlay: LinearLayout
    private lateinit var tvProgressMessage: TextView

    private var renderer: CamcorderRenderer? = null
    private var cameraManager: CameraManager? = null
    private var encoder: CamcorderMediaEncoder? = null

    private var isRecording = false
    private var isMultiFormatEnabled = false
    private var activeAspectRatio = CamcorderAspectRatio.RATIO_16_9

    private var scaleGestureDetector: ScaleGestureDetector? = null
    private var gestureDetector: GestureDetector? = null
    private var orientationEventListener: OrientationEventListener? = null

    // Seamless continuous zoom loop
    private val zoomHandler = Handler(Looper.getMainLooper())
    private var zoomStepVelocity = 0f

    private val zoomRunnable = object : Runnable {
        override fun run() {
            if (zoomStepVelocity != 0f) {
                val rend = renderer ?: return
                val currentZoom = rend.zoomRatio
                val maxZoom = rend.maxZoom
                val newZoom = (currentZoom + zoomStepVelocity).coerceIn(1.0f, maxZoom)
                applyZoom(newZoom)
                zoomHandler.postDelayed(this, 16L) // ~60 FPS continuous update
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] ?: false

        if (cameraGranted && audioGranted) {
            initCameraAndRenderer()
        } else {
            Toast.makeText(this, "Camera & Microphone permissions required", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        glSurfaceView = findViewById(R.id.glSurfaceView)
        topBar = findViewById(R.id.topBar)
        btnRecord = findViewById(R.id.btnRecord)
        btnSwitchCamera = findViewById(R.id.btnSwitchCamera)
        btnFlash = findViewById(R.id.btnFlash)
        btnZoomIn = findViewById(R.id.btnZoomIn)
        btnZoomOut = findViewById(R.id.btnZoomOut)
        tvZoomValue = findViewById(R.id.tvZoomValue)

        btnPresetSony = findViewById(R.id.btnPresetSony)
        btnPresetVhs = findViewById(R.id.btnPresetVhs)
        btnPresetHi8 = findViewById(R.id.btnPresetHi8)
        btnPresetMiniDv = findViewById(R.id.btnPresetMiniDv)

        btnRatio169 = findViewById(R.id.btnRatio169)
        btnRatio43 = findViewById(R.id.btnRatio43)
        btnRatio11 = findViewById(R.id.btnRatio11)
        btnRatio45 = findViewById(R.id.btnRatio45)
        btnRatio23 = findViewById(R.id.btnRatio23)
        btnMultiRec = findViewById(R.id.btnMultiRec)

        progressOverlay = findViewById(R.id.progressOverlay)
        tvProgressMessage = findViewById(R.id.tvProgressMessage)

        applyWindowInsets()
        setupOrientationListener()
        checkPermissions()
        setupListeners()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(topBar) { view, insets ->
            val statusBarHeight = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            view.setPadding(view.paddingLeft, statusBarHeight + 10, view.paddingRight, view.paddingBottom)
            insets
        }

        ViewCompat.setOnApplyWindowInsetsListener(btnRecord) { view, insets ->
            val navBarHeight = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val params = view.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null) {
                params.bottomMargin = navBarHeight + 28
                view.layoutParams = params
            }
            insets
        }
    }

    private fun setupOrientationListener() {
        orientationEventListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                cameraManager?.updateTargetRotation(rotation)
            }
        }
    }

    private fun checkPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            initCameraAndRenderer()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun getDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
    }

    private fun initCameraAndRenderer() {
        cameraManager = CameraManager(this, this)

        glSurfaceView.setEGLContextClientVersion(2)
        val r = CamcorderRenderer(this, glSurfaceView) { surfaceTexture ->
            runOnUiThread {
                cameraManager?.startCamera(surfaceTexture, getDisplayRotation()) { camera ->
                    val zoomState = camera.cameraInfo.zoomState.value
                    if (zoomState != null) {
                        renderer?.maxZoom = zoomState.maxZoomRatio
                    }
                }
            }
        }
        renderer = r
        glSurfaceView.setRenderer(r)
        glSurfaceView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        updateBatteryPercent()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupListeners() {
        // Pinch Zoom Gesture
        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val rend = renderer ?: return false
                val currentZoom = rend.zoomRatio
                val maxZoom = rend.maxZoom
                val newZoom = (currentZoom * detector.scaleFactor).coerceIn(1.0f, maxZoom)
                applyZoom(newZoom)
                return true
            }
        })

        // Tap Focus Gesture
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                cameraManager?.tapToFocus(e.x, e.y, glSurfaceView.width, glSurfaceView.height)
                glSurfaceView.performClick()
                return true
            }
        })

        glSurfaceView.setOnTouchListener { _, event ->
            scaleGestureDetector?.onTouchEvent(event)
            gestureDetector?.onTouchEvent(event)
            true
        }

        // Flash Button
        btnFlash.setOnClickListener {
            val nextState = !(cameraManager?.isTorchEnabled ?: false)
            cameraManager?.toggleTorch(nextState)
            if (nextState) {
                btnFlash.setImageResource(R.drawable.ic_flash_on)
                btnFlash.setColorFilter(Color.parseColor("#FFD700"))
            } else {
                btnFlash.setImageResource(R.drawable.ic_flash_off)
                btnFlash.setColorFilter(Color.WHITE)
            }
        }

        // Camera Switch Button
        btnSwitchCamera.setOnClickListener {
            cameraManager?.switchCamera { camera ->
                val zoomState = camera.cameraInfo.zoomState.value
                if (zoomState != null) {
                    renderer?.maxZoom = zoomState.maxZoomRatio
                }
            }
            btnFlash.setImageResource(R.drawable.ic_flash_off)
            btnFlash.setColorFilter(Color.WHITE)
        }

        // Seamless Continuous Zoom In / Out Touch Listeners
        setupSeamlessZoomButton(btnZoomIn, velocity = 0.015f)
        setupSeamlessZoomButton(btnZoomOut, velocity = -0.015f)

        // Preset Selector Buttons
        btnPresetSony.setOnClickListener { selectPreset(CamcorderPreset.SONY_SX60, btnPresetSony) }
        btnPresetVhs.setOnClickListener { selectPreset(CamcorderPreset.VHS, btnPresetVhs) }
        btnPresetHi8.setOnClickListener { selectPreset(CamcorderPreset.HI8, btnPresetHi8) }
        btnPresetMiniDv.setOnClickListener { selectPreset(CamcorderPreset.MINI_DV, btnPresetMiniDv) }

        // Ratio Selector Buttons
        btnRatio169.setOnClickListener { selectAspectRatio(CamcorderAspectRatio.RATIO_16_9, btnRatio169) }
        btnRatio43.setOnClickListener { selectAspectRatio(CamcorderAspectRatio.RATIO_4_3, btnRatio43) }
        btnRatio11.setOnClickListener { selectAspectRatio(CamcorderAspectRatio.RATIO_1_1, btnRatio11) }
        btnRatio45.setOnClickListener { selectAspectRatio(CamcorderAspectRatio.RATIO_4_5, btnRatio45) }
        btnRatio23.setOnClickListener { selectAspectRatio(CamcorderAspectRatio.RATIO_2_3, btnRatio23) }

        // Multi-Rec Toggle Button
        btnMultiRec.setOnClickListener {
            if (isRecording) {
                Toast.makeText(this, "Cannot change Multi-Rec during recording", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            isMultiFormatEnabled = !isMultiFormatEnabled
            if (isMultiFormatEnabled) {
                btnMultiRec.text = "Multi-Rec: ON"
                btnMultiRec.setBackgroundColor(Color.parseColor("#FF8C00"))
                Toast.makeText(this, "Multi-Format mode enabled: 3 videos (16:9, 4:3, 1:1) will be generated", Toast.LENGTH_SHORT).show()
            } else {
                btnMultiRec.text = "Multi-Rec: OFF"
                btnMultiRec.setBackgroundColor(Color.parseColor("#66000000"))
            }
        }

        // Record Button
        btnRecord.setOnClickListener {
            if (isRecording) {
                stopRecording()
            } else {
                startRecording()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSeamlessZoomButton(button: ImageButton, velocity: Float) {
        button.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    zoomStepVelocity = velocity
                    zoomHandler.removeCallbacks(zoomRunnable)
                    zoomHandler.post(zoomRunnable)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    zoomStepVelocity = 0f
                    zoomHandler.removeCallbacks(zoomRunnable)
                    button.performClick()
                    true
                }
                else -> false
            }
        }
    }

    private fun applyZoom(newZoom: Float) {
        val rend = renderer ?: return
        val clampedZoom = newZoom.coerceIn(1.0f, rend.maxZoom)
        rend.zoomRatio = clampedZoom
        rend.triggerZoomBar()
        cameraManager?.setZoomRatio(clampedZoom)
        tvZoomValue.text = String.format(Locale.US, "%.1fx", clampedZoom)
    }

    private fun selectPreset(preset: CamcorderPreset, selectedButton: Button) {
        renderer?.setPreset(preset)

        val unselectedColor = Color.parseColor("#66000000")
        val selectedColor = Color.parseColor("#FF8C00")

        btnPresetSony.setBackgroundColor(unselectedColor)
        btnPresetVhs.setBackgroundColor(unselectedColor)
        btnPresetHi8.setBackgroundColor(unselectedColor)
        btnPresetMiniDv.setBackgroundColor(unselectedColor)

        selectedButton.setBackgroundColor(selectedColor)
    }

    private fun selectAspectRatio(ratio: CamcorderAspectRatio, selectedButton: Button) {
        if (isRecording) {
            Toast.makeText(this, "Cannot change ratio while recording", Toast.LENGTH_SHORT).show()
            return
        }
        activeAspectRatio = ratio
        renderer?.currentAspectRatio = ratio

        val unselectedColor = Color.parseColor("#66000000")
        val selectedColor = Color.parseColor("#FF8C00")

        btnRatio169.setBackgroundColor(unselectedColor)
        btnRatio43.setBackgroundColor(unselectedColor)
        btnRatio11.setBackgroundColor(unselectedColor)
        btnRatio45.setBackgroundColor(unselectedColor)
        btnRatio23.setBackgroundColor(unselectedColor)

        selectedButton.setBackgroundColor(selectedColor)
    }

    private fun startRecording() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val ratioToRecord = if (isMultiFormatEnabled) CamcorderAspectRatio.RATIO_16_9 else activeAspectRatio
        val (recW, recH) = ratioToRecord.getDimensions(isLandscape)

        val enc = CamcorderMediaEncoder(this, recW, recH, 4_000_000)
        try {
            enc.prepare()
            val inputSurface = enc.inputSurface
            renderer?.startRecording(inputSurface, recW, recH)
            enc.start()
            encoder = enc
            isRecording = true

            btnRecord.setImageResource(0)
            btnRecord.setBackgroundResource(R.drawable.bg_recording_active)
            val msg = if (isMultiFormatEnabled) "Multi-Format Recording..." else "Recording (${activeAspectRatio.label})..."
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Error starting recording: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopRecording() {
        renderer?.stopRecording()
        val enc = encoder
        encoder = null
        isRecording = false

        btnRecord.setBackgroundResource(R.drawable.bg_record_button)

        if (isMultiFormatEnabled) {
            val masterFile = enc?.stopWithoutGallerySave()
            if (masterFile == null || !masterFile.exists()) {
                Toast.makeText(this, "Error: Master recording failed", Toast.LENGTH_LONG).show()
                return
            }

            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            lifecycleScope.launch {
                progressOverlay.visibility = View.VISIBLE
                val uris = MultiFormatVideoProcessor.processMultiFormatRecording(
                    context = this@MainActivity,
                    masterFile = masterFile,
                    isLandscape = isLandscape,
                    onProgress = { msg ->
                        runOnUiThread { tvProgressMessage.text = msg }
                    }
                )
                progressOverlay.visibility = View.GONE
                if (uris.size >= 3) {
                    Toast.makeText(this@MainActivity, "Saved 3 videos to Gallery (16:9, 4:3, 1:1)!", Toast.LENGTH_LONG).show()
                } else if (uris.isNotEmpty()) {
                    Toast.makeText(this@MainActivity, "Saved ${uris.size} videos to Gallery", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "Failed to save multi-format videos", Toast.LENGTH_LONG).show()
                }
            }
        } else {
            val savedUri = enc?.stop()
            if (savedUri != null) {
                Toast.makeText(this, "Saved to Gallery (Movies/RetroCam)", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Failed to save video", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateBatteryPercent() {
        val batteryStatus = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) {
            val pct = (level * 100 / scale.toFloat()).toInt()
            renderer?.batteryPercent = pct
        }
    }

    override fun onResume() {
        super.onResume()
        orientationEventListener?.enable()
        glSurfaceView.onResume()
    }

    override fun onPause() {
        orientationEventListener?.disable()
        if (isRecording) {
            stopRecording()
        }
        super.onPause()
        glSurfaceView.onPause()
    }
}
