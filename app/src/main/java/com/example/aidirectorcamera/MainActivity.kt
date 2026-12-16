package com.example.aidirectorcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.*

data class FilmRecipe(
    val id: String,
    val washColor: Int,
    val matrix: FloatArray?
)

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var viewFinder: PreviewView
    private lateinit var overlayView: OverlayView
    private lateinit var ivGhostOverlay: ImageView
    private lateinit var layoutGhostControls: LinearLayout
    private lateinit var layoutEvSlider: LinearLayout
    private lateinit var tvSubtleHint: TextView
    private lateinit var ivLastPhoto: ImageView
    private lateinit var shutterInner: View

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var photoExecutor: ExecutorService

    private var camera: androidx.camera.core.Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var lastSavedUri: Uri? = null

    private lateinit var sensorManager: SensorManager
    private var accelerometer: Sensor? = null
    private var currentRollDeg = 0f

    // Framed Interactive Features
    private var autoFrameEnabled = false
    private var skinSoftEnabled = false
    private var aspectIndex = 0 // 0=3:4, 1=4:5, 2=1:1, 3=9:16
    private val aspectLabels = listOf("3:4", "4:5", "1:1", "9:16")

    private var printFinishIndex = 0 // 0=Plain, 1=Gallery White, 2=Paper + Date
    private val printFinishLabels = listOf("Plain", "White Frame", "Film Date")

    private var poseGuideIndex = 0
    private val poseGuideLabels = listOf("Poses", "Portrait", "Full Body", "Candid", "Seated")

    // Authentic Film Stocks from Framed (CLEAN, P400, N1600, RELIC, GOLDEN, MONO)
    private val filmRecipes = listOf(
        FilmRecipe("CLEAN", Color.TRANSPARENT, null),
        FilmRecipe("P400", Color.argb(18, 255, 210, 140), floatArrayOf(
            1.06f, 0.04f, 0f, 0f, 8f,
            0f, 1.03f, 0.02f, 0f, 6f,
            0f, 0.03f, 0.94f, 0f, 4f,
            0f, 0f, 0f, 1f, 0f
        )),
        FilmRecipe("N1600", Color.argb(22, 30, 65, 75), floatArrayOf(
            0.96f, 0f, 0.04f, 0f, 4f,
            0.02f, 1.04f, 0.04f, 0f, 6f,
            0.04f, 0.06f, 1.08f, 0f, 10f,
            0f, 0f, 0f, 1f, 0f
        )),
        FilmRecipe("RELIC", Color.argb(26, 190, 140, 80), floatArrayOf(
            1.14f, 0.08f, 0f, 0f, 12f,
            0.04f, 1.00f, 0f, 0f, 6f,
            0f, 0f, 0.80f, 0f, -4f,
            0f, 0f, 0f, 1f, 0f
        )),
        FilmRecipe("GOLDEN", Color.argb(28, 255, 175, 0), floatArrayOf(
            1.16f, 0.05f, 0f, 0f, 10f,
            0f, 1.05f, 0f, 0f, 4f,
            0f, 0f, 0.85f, 0f, -8f,
            0f, 0f, 0f, 1f, 0f
        )),
        FilmRecipe("MONO", Color.argb(14, 0, 0, 0), floatArrayOf(
            0.34f, 0.58f, 0.08f, 0f, 4f,
            0.34f, 0.58f, 0.08f, 0f, 4f,
            0.34f, 0.58f, 0.08f, 0f, 4f,
            0f, 0f, 0f, 1f, 0f
        ))
    )
    private var activeFilmIndex = 1 // Default to P400 film look

    // Ghost Overlay Multi-Touch Pinch, Rotate & Drag
    private var ghostScale = 1.0f
    private var ghostRotation = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var prevAngle = 0f
    private lateinit var scaleDetector: ScaleGestureDetector

    // Draw-Your-Own-Frame Gesture State
    private var drawStartX = 0f
    private var drawStartY = 0f
    private var isDrawingFrame = false
    private var wasAlignedLastFrame = false

    private val poseDetector by lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build()
        )
    }

    private val pickOverlayLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let {
                ivGhostOverlay.setImageURI(it)
                ivGhostOverlay.visibility = View.VISIBLE
                layoutGhostControls.visibility = View.VISIBLE
                resetGhostTransform()
                tvSubtleHint.text = "PINCH, ROTATE OR DRAG OVERLAY TO MATCH POSE"
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewFinder = findViewById(R.id.viewFinder)
        overlayView = findViewById(R.id.overlayView)
        ivGhostOverlay = findViewById(R.id.ivGhostOverlay)
        layoutGhostControls = findViewById(R.id.layoutGhostControls)
        layoutEvSlider = findViewById(R.id.layoutEvSlider)
        tvSubtleHint = findViewById(R.id.tvSubtleHint)
        ivLastPhoto = findViewById(R.id.ivLastPhoto)
        shutterInner = findViewById(R.id.shutterInner)

        cameraExecutor = Executors.newSingleThreadExecutor()
        photoExecutor = Executors.newCachedThreadPool()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        // Apply default P400 film look
        overlayView.filmWashColor = filmRecipes[activeFilmIndex].washColor

        setupGhostTouchGestures()
        setupViewfinderTouchToFrameAndFocus()
        setupControls()

        // Smooth fade-out of Vijay's View splash screen
        val splash = findViewById<LinearLayout>(R.id.splashOverlay)
        splash.postDelayed({
            splash.animate().alpha(0f).setDuration(300).withEndAction {
                splash.visibility = View.GONE
            }.start()
        }, 1100)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun resetGhostTransform() {
        ghostScale = 1.0f
        ghostRotation = 0f
        ivGhostOverlay.scaleX = 1f
        ivGhostOverlay.scaleY = 1f
        ivGhostOverlay.rotation = 0f
        ivGhostOverlay.translationX = 0f
        ivGhostOverlay.translationY = 0f
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGhostTouchGestures() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                ghostScale = (ghostScale * detector.scaleFactor).coerceIn(0.35f, 3.5f)
                ivGhostOverlay.scaleX = ghostScale
                ivGhostOverlay.scaleY = ghostScale
                return true
            }
        })

        ivGhostOverlay.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        prevAngle = getPointerAngle(event)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 2) {
                        val currAngle = getPointerAngle(event)
                        ghostRotation += (currAngle - prevAngle)
                        v.rotation = ghostRotation
                        prevAngle = currAngle
                    } else if (!scaleDetector.isInProgress) {
                        v.translationX += (event.rawX - lastTouchX)
                        v.translationY += (event.rawY - lastTouchY)
                        lastTouchX = event.rawX
                        lastTouchY = event.rawY
                    }
                }
            }
            true
        }

        findViewById<SeekBar>(R.id.seekGhostOpacity).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                ivGhostOverlay.alpha = progress / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<TextView>(R.id.btnResetGhost).setOnClickListener { resetGhostTransform() }

        findViewById<TextView>(R.id.btnCloseGhost).setOnClickListener {
            ivGhostOverlay.setImageDrawable(null)
            ivGhostOverlay.visibility = View.GONE
            layoutGhostControls.visibility = View.GONE
            updateStatusLine()
        }
    }

    private fun getPointerAngle(event: MotionEvent): Float {
        val dx = (event.getX(0) - event.getX(1)).toDouble()
        val dy = (event.getY(0) - event.getY(1)).toDouble()
        return Math.toDegrees(atan2(dy, dx)).toFloat()
    }

    // --- FRAMED FEATURE: TAP TO FOCUS/EV OR DRAG TO DRAW YOUR OWN FRAME ---
    @SuppressLint("ClickableViewAccessibility")
    private fun setupViewfinderTouchToFrameAndFocus() {
        overlayView.setOnTouchListener { _, event ->
            val w = overlayView.width.toFloat().coerceAtLeast(1f)
            val h = overlayView.height.toFloat().coerceAtLeast(1f)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drawStartX = event.x
                    drawStartY = event.y
                    isDrawingFrame = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot(event.x - drawStartX, event.y - drawStartY)
                    if (dist > 45f) {
                        isDrawingFrame = true
                        val left = min(drawStartX, event.x) / w
                        val right = max(drawStartX, event.x) / w
                        val top = min(drawStartY, event.y) / h
                        val bottom = max(drawStartY, event.y) / h
                        overlayView.targetRectNorm = RectF(left, top, right, bottom)
                        overlayView.invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (isDrawingFrame) {
                        tvSubtleHint.text = "CUSTOM FRAME LOCKED  •  LINE UP SUBJECT"
                    } else {
                        // Single Tap: Trigger iOS Yellow Focus Box + Show Exposure Slider
                        triggerTapToFocus(event.x, event.y)
                    }
                }
            }
            true
        }
    }

    private fun triggerTapToFocus(x: Float, y: Float) {
        val cam = camera ?: return
        overlayView.focusTapPoint = PointF(x, y)
        overlayView.focusTapTimestamp = System.currentTimeMillis()
        overlayView.invalidate()

        layoutEvSlider.visibility = View.VISIBLE
        layoutEvSlider.removeCallbacks(hideEvRunnable)
        layoutEvSlider.postDelayed(hideEvRunnable, 3500)

        val pt = viewFinder.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    private val hideEvRunnable = Runnable {
        layoutEvSlider.visibility = View.GONE
    }

    private fun setupControls() {
        // Top Bar: Aspect Ratio (3:4, 4:5, 1:1, 9:16)
        val btnAspect = findViewById<TextView>(R.id.btnAspect)
        btnAspect.setOnClickListener {
            aspectIndex = (aspectIndex + 1) % aspectLabels.size
            overlayView.aspectMode = aspectIndex
            btnAspect.text = aspectLabels[aspectIndex]
            overlayView.invalidate()
        }

        // Top Bar: Grid & Level Toggle
        val btnGrid = findViewById<TextView>(R.id.btnGridLevel)
        btnGrid.setOnClickListener {
            overlayView.showGrid = !overlayView.showGrid
            btnGrid.setTextColor(if (overlayView.showGrid) Color.parseColor("#FFD60A") else Color.parseColor("#8E8E93"))
            overlayView.invalidate()
        }

        // Top Bar: Print Frame Finishing (Plain, White Frame, Film Date Stamp)
        val btnPrint = findViewById<TextView>(R.id.btnPrintFinish)
        btnPrint.setOnClickListener {
            printFinishIndex = (printFinishIndex + 1) % printFinishLabels.size
            btnPrint.text = printFinishLabels[printFinishIndex]
            btnPrint.setTextColor(if (printFinishIndex > 0) Color.parseColor("#FFD60A") else Color.WHITE)
        }

        // Top Bar: Skin Softening Toggle
        val btnSoft = findViewById<TextView>(R.id.btnSkinSmooth)
        btnSoft.setOnClickListener {
            skinSoftEnabled = !skinSoftEnabled
            btnSoft.text = if (skinSoftEnabled) "Soft: ON" else "Soft: OFF"
            btnSoft.setTextColor(if (skinSoftEnabled) Color.parseColor("#FFD60A") else Color.parseColor("#AEAEB2"))
        }

        // Exposure Slider
        findViewById<SeekBar>(R.id.seekExposure).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val cam = camera ?: return
                val state = cam.cameraInfo.exposureState
                if (state.isExposureCompensationSupported) {
                    val range = state.exposureCompensationRange
                    val normalized = (progress - 50) / 50f
                    val idx = (normalized * range.upper).toInt().coerceIn(range.lower, range.upper)
                    cam.cameraControl.setExposureCompensationIndex(idx)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Film Stock Carousel
        val filmViews = listOf(
            findViewById<TextView>(R.id.filmClean),
            findViewById<TextView>(R.id.filmP400),
            findViewById<TextView>(R.id.filmN1600),
            findViewById<TextView>(R.id.filmRelic),
            findViewById<TextView>(R.id.filmGolden),
            findViewById<TextView>(R.id.filmMono)
        )
        filmViews.forEachIndexed { index, textView ->
            textView.setOnClickListener {
                activeFilmIndex = index
                filmViews.forEachIndexed { i, tv ->
                    tv.setTextColor(if (i == index) Color.parseColor("#FFD60A") else Color.parseColor("#8E8E93"))
                }
                overlayView.filmWashColor = filmRecipes[index].washColor
                overlayView.invalidate()
                updateStatusLine()
            }
        }

        // Framed Action Pills: Overlay | Poses | Auto Frame
        findViewById<TextView>(R.id.btnLoadOverlay).setOnClickListener {
            pickOverlayLauncher.launch("image/*")
        }

        val btnPoses = findViewById<TextView>(R.id.btnPoseLibrary)
        btnPoses.setOnClickListener {
            poseGuideIndex = (poseGuideIndex + 1) % poseGuideLabels.size
            overlayView.poseGuideIndex = poseGuideIndex
            btnPoses.text = poseGuideLabels[poseGuideIndex]
            btnPoses.setTextColor(if (poseGuideIndex > 0) Color.parseColor("#FFD60A") else Color.WHITE)
            overlayView.invalidate()
        }

        val btnAutoFrame = findViewById<TextView>(R.id.btnAutoScan)
        btnAutoFrame.setOnClickListener {
            autoFrameEnabled = !autoFrameEnabled
            if (autoFrameEnabled) {
                btnAutoFrame.text = "Auto Frame: ON"
                btnAutoFrame.setBackgroundColor(Color.parseColor("#FFD60A"))
                btnAutoFrame.setTextColor(Color.BLACK)
                // Place ideal Rule-of-Thirds composition reticle
                overlayView.targetRectNorm = RectF(0.24f, 0.20f, 0.76f, 0.78f)
                tvSubtleHint.text = "SCANNING SUBJECT  •  ALIGN INSIDE BRACKETS"
            } else {
                btnAutoFrame.text = "Auto Frame"
                btnAutoFrame.setBackgroundColor(Color.parseColor("#2C2C2E"))
                btnAutoFrame.setTextColor(Color.parseColor("#FFD60A"))
                overlayView.targetRectNorm = null
                overlayView.subjectRectNorm = null
                updateStatusLine()
            }
            overlayView.invalidate()
        }

        // Shutter Button
        findViewById<FrameLayout>(R.id.btnShutter).setOnClickListener {
            shutterInner.animate().scaleX(0.84f).scaleY(0.84f).setDuration(80).withEndAction {
                shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
            }.start()
            capturePhoto()
        }

        // Flip Front/Back Camera
        findViewById<TextView>(R.id.btnFlipLens).setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }

        // Open Last Photo in Gallery
        ivLastPhoto.setOnClickListener {
            lastSavedUri?.let { uri ->
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            }
        }
    }

    private fun updateStatusLine() {
        val filmName = filmRecipes[activeFilmIndex].id
        tvSubtleHint.text = "$filmName FILM  •  TAP FOCUS OR DRAG FRAME"
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = viewFinder.surfaceProvider
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

            val analyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { proxy -> analyzeSubjectFrame(proxy) }
                }

            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, analyzer)

                camera?.let { cam ->
                    val cam2 = Camera2CameraControl.from(cam.cameraControl)
                    val opts = CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                        .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                        .build()
                    cam2.setCaptureRequestOptions(opts)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyzeSubjectFrame(imageProxy: ImageProxy) {
        val target = overlayView.targetRectNorm
        if (target == null) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image ?: run {
            imageProxy.close()
            return
        }
        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImg = InputImage.fromMediaImage(mediaImage, rotation)
        val effW = (if (rotation == 90 || rotation == 270) inputImg.height else inputImg.width).toFloat()
        val effH = (if (rotation == 90 || rotation == 270) inputImg.width else inputImg.height).toFloat()

        poseDetector.process(inputImg)
            .addOnSuccessListener { pose: Pose ->
                val lms = pose.allPoseLandmarks.filter { it.inFrameLikelihood > 0.55f }
                runOnUiThread {
                    if (lms.isEmpty()) {
                        overlayView.subjectRectNorm = null
                        overlayView.isFrameAligned = false
                    } else {
                        var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
                        for (lm in lms) {
                            var nx = lm.position.x / effW
                            val ny = lm.position.y / effH
                            if (lensFacing == CameraSelector.LENS_FACING_FRONT) nx = 1f - nx
                            minX = min(minX, nx); maxX = max(maxX, nx)
                            minY = min(minY, ny); maxY = max(maxY, ny)
                        }
                        val subj = RectF(minX, minY, maxX, maxY)
                        overlayView.subjectRectNorm = subj

                        val aligned = abs(subj.centerX() - target.centerX()) < 0.08f &&
                            abs(subj.centerY() - target.centerY()) < 0.10f
                        overlayView.isFrameAligned = aligned
                        shutterInner.setBackgroundColor(
                            if (aligned) Color.parseColor("#FFD60A") else Color.WHITE
                        )
                        if (aligned && !wasAlignedLastFrame) {
                            triggerSubtleHaptic()
                            tvSubtleHint.text = "FRAMED PERFECTLY  •  TAP SHUTTER"
                        }
                        wasAlignedLastFrame = aligned
                    }
                    overlayView.invalidate()
                }
            }
            .addOnCompleteListener { imageProxy.close() }
    }

    private fun triggerSubtleHaptic() {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {}
    }

    private fun capturePhoto() {
        val capture = imageCapture ?: return
        capture.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(imageProxy: ImageProxy) {
                val raw = imageProxy.toBitmap()
                val rotation = imageProxy.imageInfo.rotationDegrees
                imageProxy.close()

                photoExecutor.execute {
                    val matrix = Matrix().apply {
                        postRotate(rotation.toFloat())
                        if (lensFacing == CameraSelector.LENS_FACING_FRONT) postScale(-1f, 1f)
                    }
                    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                    val cropped = cropToAspect(rotated)
                    val softened = if (skinSoftEnabled) applySubtleSkinSoften(cropped) else cropped
                    val graded = applyFilmLook(softened)
                    val finished = applyPrintFinish(graded)
                    saveToCameraRoll(finished)
                }
            }

            override fun onError(exc: ImageCaptureException) {
                Toast.makeText(baseContext, "Capture error: ${exc.message}", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun cropToAspect(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        return when (aspectIndex) {
            0 -> { // 3:4
                val th = min(h, (w * 4) / 3)
                Bitmap.createBitmap(src, 0, (h - th) / 2, w, th)
            }
            1 -> { // 4:5
                val th = min(h, (w * 5) / 4)
                Bitmap.createBitmap(src, 0, (h - th) / 2, w, th)
            }
            2 -> { // 1:1
                val s = min(w, h)
                Bitmap.createBitmap(src, (w - s) / 2, (h - s) / 2, s, s)
            }
            else -> src // 9:16
        }
    }

    private fun applySubtleSkinSoften(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(src, 0f, 0f, null)
        // Soft-focus bloom blend (22% opacity scaled soften)
        val small = Bitmap.createScaledBitmap(src, src.width / 8, src.height / 8, true)
        val blurred = Bitmap.createScaledBitmap(small, src.width, src.height, true)
        val blendPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 55 }
        canvas.drawBitmap(blurred, 0f, 0f, blendPaint)
        return out
    }

    private fun applyFilmLook(src: Bitmap): Bitmap {
        val matrixVals = filmRecipes[activeFilmIndex].matrix ?: return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(matrixVals))
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun applyPrintFinish(src: Bitmap): Bitmap {
        if (printFinishIndex == 0) return src
        val borderSide = (src.width * 0.045f).toInt()
        val bottomExtra = if (printFinishIndex == 2) (src.height * 0.10f).toInt() else borderSide
        val outW = src.width + borderSide * 2
        val outH = src.height + borderSide + bottomExtra

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(if (printFinishIndex == 1) Color.WHITE else Color.parseColor("#F7F4EC"))
        canvas.drawBitmap(src, borderSide.toFloat(), borderSide.toFloat(), null)

        if (printFinishIndex == 2) {
            // Classic Analog Film Date Stamp + Lens Specs
            val stamp = SimpleDateFormat("''yy  MM  dd", Locale.US).format(Date())
            val stampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF6D00")
                textSize = (src.width * 0.032f)
                typeface = Typeface.MONOSPACE
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(
                "$stamp  •  ${filmRecipes[activeFilmIndex].id}",
                (outW - borderSide).toFloat(),
                (outH - borderSide * 0.8f),
                stampPaint
            )
        }
        return out
    }

    private fun saveToCameraRoll(bitmap: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VijaysView_${filmRecipes[activeFilmIndex].id}_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            lastSavedUri = uri
        }
        runOnUiThread {
            ivLastPhoto.setImageBitmap(bitmap)
            Toast.makeText(baseContext, "Saved (${filmRecipes[activeFilmIndex].id})", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_ACCELEROMETER) {
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            currentRollDeg = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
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

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        photoExecutor.shutdown()
        poseDetector.close()
    }
}
