package com.example.aidirectorcamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PointF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.*

data class CameraPreset(
    val name: String,
    val targetSubjectFill: Float, // Ideal % of screen height subject should fill
    val idealPitchDeg: Float,     // Ideal phone tilt angle (0 = eye-level, +18 = upward low angle)
    val evBiasOffset: Int,        // Lighting brightness tweak
    val preferFrontCamera: Boolean
)

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var viewFinder: PreviewView
    private lateinit var overlayView: OverlayView
    private lateinit var tvAutoMetrics: TextView
    private lateinit var cameraExecutor: ExecutorService

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    private lateinit var sensorManager: SensorManager
    private var accelerometer: Sensor? = null
    private var currentPitchDeg = 0f

    private var currentZoom = 1.0f
    private var lastHardwareAdjustTime = 0L
    private var autoSnapEnabled = true
    private var alignedStartTime = 0L
    private var isCapturing = false

    // 4 Built-In Smart Presets
    private val presets = mapOf(
        "Portrait" to CameraPreset("Portrait", targetSubjectFill = 0.65f, idealPitchDeg = 2f, evBiasOffset = 1, preferFrontCamera = false),
        "Full Body" to CameraPreset("Full Body", targetSubjectFill = 0.80f, idealPitchDeg = 5f, evBiasOffset = 0, preferFrontCamera = false),
        "Hero Low-Angle" to CameraPreset("Hero Low-Angle", targetSubjectFill = 0.78f, idealPitchDeg = 18f, evBiasOffset = 0, preferFrontCamera = false),
        "Selfie / Vlog" to CameraPreset("Selfie / Vlog", targetSubjectFill = 0.60f, idealPitchDeg = -6f, evBiasOffset = 2, preferFrontCamera = true)
    )
    private var activePreset = presets["Portrait"]!!

    private val poseDetector by lazy {
        val options = PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .build()
        PoseDetection.getClient(options)
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewFinder = findViewById(R.id.viewFinder)
        overlayView = findViewById(R.id.overlayView)
        tvAutoMetrics = findViewById(R.id.tvAutoMetrics)

        cameraExecutor = Executors.newSingleThreadExecutor()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        setupButtons()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun setupButtons() {
        val btnPortrait = findViewById<Button>(R.id.btnPresetPortrait)
        val btnFullBody = findViewById<Button>(R.id.btnPresetFullBody)
        val btnLowAngle = findViewById<Button>(R.id.btnPresetLowAngle)
        val btnSelfie = findViewById<Button>(R.id.btnPresetSelfie)
        val presetButtons = listOf(btnPortrait, btnFullBody, btnLowAngle, btnSelfie)

        fun selectPreset(presetKey: String, selectedBtn: Button) {
            activePreset = presets[presetKey]!!
            alignedStartTime = 0L

            // Highlight active preset button
            for (btn in presetButtons) {
                val isSelected = btn == selectedBtn
                btn.backgroundTintList = ColorStateList.valueOf(
                    if (isSelected) Color.parseColor("#00FF88") else Color.parseColor("#2A2A35")
                )
                btn.setTextColor(if (isSelected) Color.BLACK else Color.WHITE)
            }

            // Switch camera automatically if preset prefers Front vs Back
            val targetLens = if (activePreset.preferFrontCamera)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            if (lensFacing != targetLens) {
                lensFacing = targetLens
                currentZoom = 1.0f
                startCamera()
            }
        }

        btnPortrait.setOnClickListener { selectPreset("Portrait", btnPortrait) }
        btnFullBody.setOnClickListener { selectPreset("Full Body", btnFullBody) }
        btnLowAngle.setOnClickListener { selectPreset("Hero Low-Angle", btnLowAngle) }
        btnSelfie.setOnClickListener { selectPreset("Selfie / Vlog", btnSelfie) }

        val btnAutoSnap = findViewById<Button>(R.id.btnToggleAutoSnap)
        btnAutoSnap.setOnClickListener {
            autoSnapEnabled = !autoSnapEnabled
            alignedStartTime = 0L
            overlayView.countdownText = ""
            btnAutoSnap.text = if (autoSnapEnabled) "Auto-Snap: ON" else "Auto-Snap: OFF"
            btnAutoSnap.backgroundTintList = ColorStateList.valueOf(
                if (autoSnapEnabled) Color.parseColor("#00695C") else Color.parseColor("#424242")
            )
        }

        findViewById<Button>(R.id.btnFlipCamera).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            currentZoom = 1.0f
            startCamera()
        }

        // Long-press Flip button to toggle Rule-of-Thirds grid
        findViewById<Button>(R.id.btnFlipCamera).setOnLongClickListener {
            overlayView.showGrid = !overlayView.showGrid
            Toast.makeText(this, "Grid: ${if (overlayView.showGrid) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            true
        }

        findViewById<Button>(R.id.btnCapture).setOnClickListener { takePhoto() }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = viewFinder.surfaceProvider
            }
            imageCapture = ImageCapture.Builder().build()

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy -> processFrame(imageProxy) }
                }

            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, selector, preview, imageCapture, imageAnalyzer)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun processFrame(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image ?: run {
            imageProxy.close()
            return
        }

        // Measure scene brightness (luminance)
        val yBuffer = imageProxy.planes[0].buffer
        val data = ByteArray(yBuffer.remaining())
        yBuffer.get(data)
        var sum = 0L
        for (i in data.indices step 16) sum += (data[i].toInt() and 0xFF)
        val luminance = sum / (data.size / 16).coerceAtLeast(1)

        val rotation = imageProxy.imageInfo.rotationDegrees
        val image = InputImage.fromMediaImage(mediaImage, rotation)

        // Account for sensor rotation so coordinates match portrait screen
        val effectiveW = if (rotation == 90 || rotation == 270) image.height else image.width
        val effectiveH = if (rotation == 90 || rotation == 270) image.width else image.height

        poseDetector.process(image)
            .addOnSuccessListener { pose ->
                runOnUiThread {
                    evaluateAndGuide(pose.allPoseLandmarks, luminance, effectiveW.toFloat(), effectiveH.toFloat())
                }
            }
            .addOnCompleteListener { imageProxy.close() }
    }

    private fun evaluateAndGuide(
        landmarks: List<PoseLandmark>,
        luminance: Long,
        frameW: Float,
        frameH: Float
    ) {
        val cam = camera ?: return
        val now = System.currentTimeMillis()

        // 1. AUTO EXPOSURE (Lighting + Preset EV Bias)
        var lightStatus = "Balanced"
        if (now - lastHardwareAdjustTime > 350) {
            val expState = cam.cameraInfo.exposureState
            if (expState.isExposureCompensationSupported) {
                val range = expState.exposureCompensationRange
                val baseEv = when {
                    luminance < 75 -> (range.upper * 0.55).toInt().also { lightStatus = "Low Light (+EV)" }
                    luminance > 205 -> (range.lower * 0.45).toInt().also { lightStatus = "Bright (-EV)" }
                    else -> 0
                }
                val finalEv = (baseEv + activePreset.evBiasOffset).coerceIn(range.lower, range.upper)
                cam.cameraControl.setExposureCompensationIndex(finalEv)
            }
        }

        if (landmarks.isEmpty()) {
            alignedStartTime = 0L
            overlayView.isAligned = false
            overlayView.posePoints = emptyList()
            overlayView.offsetX = 0f
            overlayView.tiltErrorDeg = currentPitchDeg - activePreset.idealPitchDeg
            overlayView.guidanceText = "Step into frame (${activePreset.name})"
            overlayView.countdownText = ""
            overlayView.invalidate()
            return
        }

        // 2. CALCULATE SUBJECT BOUNDS & LANDMARKS
        var minX = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var minY = Float.MAX_VALUE
        var maxY = Float.MIN_VALUE
        val normalizedPoints = mutableListOf<PointF>()

        for (lm in landmarks) {
            if (lm.inFrameLikelihood > 0.55f) {
                var nx = lm.position.x / frameW
                val ny = lm.position.y / frameH
                if (lensFacing == CameraSelector.LENS_FACING_FRONT) nx = 1f - nx // Mirror front cam
                normalizedPoints.add(PointF(nx, ny))

                minX = min(minX, nx)
                maxX = max(maxX, nx)
                minY = min(minY, ny)
                maxY = max(maxY, ny)
            }
        }
        overlayView.posePoints = normalizedPoints

        val subjectHeightFill = (maxY - minY).coerceIn(0.05f, 1.0f)
        val subjectCenterX = (minX + maxX) / 2f
        val horizontalError = subjectCenterX - 0.5f // 0 means dead center
        val tiltError = currentPitchDeg - activePreset.idealPitchDeg

        // 3. AUTO ZOOM TO MATCH PRESET FRAMING
        if (now - lastHardwareAdjustTime > 350) {
            lastHardwareAdjustTime = now
            val maxZoom = cam.cameraInfo.zoomState.value?.maxZoomRatio ?: 4.0f
            val fillDiff = activePreset.targetSubjectFill - subjectHeightFill

            if (abs(fillDiff) > 0.08f) {
                currentZoom = (currentZoom + (fillDiff * 0.6f)).coerceIn(1.0f, maxZoom)
                cam.cameraControl.setZoomRatio(currentZoom)
            }
        }

        // 4. DIRECTIONAL MOVEMENT & ANGLE COACHING
        val isCenteredHorizontally = abs(horizontalError) < 0.09f
        val isAngleGood = abs(tiltError) < 7.0f
        val isZoomGood = abs(activePreset.targetSubjectFill - subjectHeightFill) < 0.14f

        val instruction = when {
            horizontalError < -0.09f -> "⬅ Move camera LEFT"
            horizontalError > 0.09f -> "➡ Move camera RIGHT"
            tiltError < -7.0f -> "⬆ Tilt camera UP"
            tiltError > 7.0f -> "⬇ Tilt camera DOWN"
            subjectHeightFill > activePreset.targetSubjectFill + 0.14f && currentZoom <= 1.05f -> "🚶 Step back slightly"
            !isZoomGood -> "🔍 Auto-adjusting zoom..."
            else -> "✨ Perfect! Hold steady"
        }

        val allAligned = isCenteredHorizontally && isAngleGood && isZoomGood
        overlayView.offsetX = horizontalError
        overlayView.tiltErrorDeg = tiltError
        overlayView.isAligned = allAligned
        overlayView.guidanceText = instruction

        // 5. HANDS-FREE AUTO-SHUTTER COUNTDOWN
        if (allAligned && autoSnapEnabled && !isCapturing) {
            if (alignedStartTime == 0L) alignedStartTime = now
            val elapsed = now - alignedStartTime
            when {
                elapsed < 700 -> overlayView.countdownText = "2"
                elapsed < 1400 -> overlayView.countdownText = "1"
                else -> {
                    overlayView.countdownText = ""
                    alignedStartTime = 0L
                    takePhoto()
                }
            }
        } else {
            alignedStartTime = 0L
            overlayView.countdownText = ""
        }

        overlayView.invalidate()
        tvAutoMetrics.text = "${activePreset.name} | Zoom: ${String.format("%.1f", currentZoom)}x | Light: $lightStatus"
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_ACCELEROMETER) {
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            currentPitchDeg = Math.toDegrees(atan2(z.toDouble(), sqrt((x * x + y * y).toDouble()))).toFloat()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onResume() {
        super.onResume()
        accelerometer?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        isCapturing = true
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "AI_Shot_${activePreset.name}_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    isCapturing = false
                    Toast.makeText(baseContext, "Perfect ${activePreset.name} shot saved!", Toast.LENGTH_SHORT).show()
                }
                override fun onError(exc: ImageCaptureException) {
                    isCapturing = false
                    Toast.makeText(baseContext, "Capture error: ${exc.message}", Toast.LENGTH_SHORT).show()
                }
            })
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        poseDetector.close()
    }
}
