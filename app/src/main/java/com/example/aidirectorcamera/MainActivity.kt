package com.example.aidirectorcamera

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.speech.tts.TextToSpeech
import android.util.Base64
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
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.*

data class CameraPreset(
    val name: String,
    val targetSubjectFill: Float,
    val idealPitchDeg: Float,
    val targetScreenX: Float,
    val evBiasOffset: Int,
    val preferFrontCamera: Boolean
)

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var viewFinder: PreviewView
    private lateinit var overlayView: OverlayView
    private lateinit var ivGhostOverlay: ImageView
    private lateinit var layoutOverlayControls: LinearLayout
    private lateinit var tvAutoMetrics: TextView
    private lateinit var tvAiCritiqueBanner: TextView
    private lateinit var ivLastThumbnail: ImageView
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var photoSaveExecutor: ExecutorService

    private var camera: androidx.camera.core.Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var deviceProfileSummary = ""
    private var lastSavedPhotoUri: Uri? = null

    private lateinit var sensorManager: SensorManager
    private var accelerometer: Sensor? = null
    private var currentPitchDeg = 0f
    private var currentRollDeg = 0f

    private var currentZoom = 1.0f
    private var lastHardwareAdjustTime = 0L
    private var lastFocusTime = 0L
    private var autoSnapEnabled = true
    private var voiceEnabled = true
    private var alignedStartTime = 0L
    private var isCapturing = false
    private var isSubjectSmilingOrReady = true

    private var tts: TextToSpeech? = null
    private var lastSpokenInstruction = ""
    private var lastSpokenTime = 0L
    private var latestFrameBitmap: Bitmap? = null

    private var ghostScale = 1.0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private lateinit var scaleDetector: ScaleGestureDetector

    private val filmLooks = listOf(
        Triple("Natural", Color.TRANSPARENT, null),
        Triple("Golden Hour", Color.argb(26, 255, 179, 0), floatArrayOf(
            1.12f, 0.05f, 0f, 0f, 10f,
            0f, 1.04f, 0f, 0f, 4f,
            0f, 0f, 0.88f, 0f, -6f,
            0f, 0f, 0f, 1f, 0f
        )),
        Triple("Moody Film", Color.argb(28, 20, 45, 65), floatArrayOf(
            0.94f, 0f, 0f, 0f, -6f,
            0f, 0.98f, 0.03f, 0f, -4f,
            0f, 0.04f, 1.08f, 0f, 6f,
            0f, 0f, 0f, 1f, 0f
        )),
        Triple("B&W Noir", Color.argb(18, 0, 0, 0), floatArrayOf(
            0.33f, 0.59f, 0.11f, 0f, 0f,
            0.33f, 0.59f, 0.11f, 0f, 0f,
            0.33f, 0.59f, 0.11f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        ))
    )
    private var filmIndex = 0
    private val aspectNames = listOf("Full", "3:4", "1:1", "9:16")
    private var aspectIndex = 0
    private val poseGuideNames = listOf("Outline", "Standing", "Portrait", "S-Curve")
    private var poseGuideIndex = 0

    private val presets = mapOf(
        "Auto Portrait" to CameraPreset("Auto Portrait", 0.65f, 2f, 0.50f, 1, false),
        "Full Body" to CameraPreset("Full Body", 0.80f, 5f, 0.50f, 0, false),
        "Hero Low-Angle" to CameraPreset("Hero Low-Angle", 0.78f, 18f, 0.50f, 0, false),
        "Rule of Thirds" to CameraPreset("Rule of Thirds", 0.68f, 3f, 0.36f, 0, false),
        "Selfie / Vlog" to CameraPreset("Selfie / Vlog", 0.60f, -6f, 0.50f, 2, true)
    )
    private var activePreset = presets["Auto Portrait"]!!

    private val poseDetector by lazy {
        PoseDetection.getClient(
            PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build()
        )
    }

    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
    }

    private val pickReferenceImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let {
                ivGhostOverlay.setImageURI(it)
                ivGhostOverlay.visibility = View.VISIBLE
                layoutOverlayControls.visibility = View.VISIBLE
                ghostScale = 1.0f
                ivGhostOverlay.scaleX = 1f
                ivGhostOverlay.scaleY = 1f
                ivGhostOverlay.translationX = 0f
                ivGhostOverlay.translationY = 0f
                Toast.makeText(this, "Drag or pinch reference photo to align!", Toast.LENGTH_SHORT).show()
            }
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
        ivGhostOverlay = findViewById(R.id.ivGhostOverlay)
        layoutOverlayControls = findViewById(R.id.layoutOverlayControls)
        tvAutoMetrics = findViewById(R.id.tvAutoMetrics)
        tvAiCritiqueBanner = findViewById(R.id.tvAiCritiqueBanner)
        ivLastThumbnail = findViewById(R.id.ivLastThumbnail)

        cameraExecutor = Executors.newSingleThreadExecutor()
        photoSaveExecutor = Executors.newCachedThreadPool()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        deviceProfileSummary = detectDeviceCameraHardware()
        findViewById<TextView>(R.id.tvSplashHardware).text = "Optimized for $deviceProfileSummary"

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale.US
        }

        setupGhostOverlayGestures()
        setupButtons()

        val splash = findViewById<LinearLayout>(R.id.splashOverlay)
        splash.postDelayed({
            splash.animate().alpha(0f).setDuration(350).withEndAction {
                splash.visibility = View.GONE
            }.start()
        }, 1400)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun detectDeviceCameraHardware(): String {
        val brand = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        return try {
            val camManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camCount = camManager.cameraIdList.size
            var hasFullPro = false
            var maxMegapixels = 0
            for (id in camManager.cameraIdList) {
                val chars = camManager.getCameraCharacteristics(id)
                val level = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                if (level == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 ||
                    level == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL) {
                    hasFullPro = true
                }
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                if (activeRect != null) {
                    val mp = (activeRect.width() * activeRect.height()) / 1_000_000
                    if (mp > maxMegapixels) maxMegapixels = mp
                }
            }
            val tier = if (hasFullPro) "Pro-Sensor" else "Smart-HDR"
            "$brand $model ($camCount Lenses • ${maxMegapixels}MP $tier)"
        } catch (e: Exception) {
            "$brand $model (Adaptive AI)"
        }
    }

    // --- BUILT-IN ANDROID HARDWARE KEYSTORE AES-256 ENCRYPTION (ZERO EXTERNAL DEPS) ---
    private fun getOrCreateKeystoreKey(): SecretKey {
        val alias = "VijaysViewApiKeyAlias"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.getKey(alias, null)?.let { return it as SecretKey }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun saveEncryptedApiKey(plainKey: String) {
        val prefs = getSharedPreferences("vijays_view_vault", Context.MODE_PRIVATE)
        if (plainKey.isEmpty()) {
            prefs.edit().remove("enc_key").remove("enc_iv").apply()
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeystoreKey())
            val encryptedBytes = cipher.doFinal(plainKey.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString("enc_key", Base64.encodeToString(encryptedBytes, Base64.NO_WRAP))
                .putString("enc_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        } catch (e: Exception) {
            prefs.edit().putString("fallback_key", plainKey).apply()
        }
    }

    private fun loadEncryptedApiKey(): String {
        val prefs = getSharedPreferences("vijays_view_vault", Context.MODE_PRIVATE)
        val encKey = prefs.getString("enc_key", null)
        val encIv = prefs.getString("enc_iv", null)
        if (encKey != null && encIv != null) {
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                val spec = GCMParameterSpec(128, Base64.decode(encIv, Base64.NO_WRAP))
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKeystoreKey(), spec)
                String(cipher.doFinal(Base64.decode(encKey, Base64.NO_WRAP)), Charsets.UTF_8)
            } catch (e: Exception) {
                ""
            }
        }
        return prefs.getString("fallback_key", "") ?: ""
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGhostOverlayGestures() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                ghostScale = (ghostScale * detector.scaleFactor).coerceIn(0.4f, 3.0f)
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
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleDetector.isInProgress) {
                        v.translationX += (event.rawX - lastTouchX)
                        v.translationY += (event.rawY - lastTouchY)
                        lastTouchX = event.rawX
                        lastTouchY = event.rawY
                    }
                }
            }
            true
        }

        findViewById<SeekBar>(R.id.seekOverlayOpacity).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                ivGhostOverlay.alpha = progress / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        findViewById<Button>(R.id.btnClearOverlay).setOnClickListener {
            ivGhostOverlay.setImageDrawable(null)
            ivGhostOverlay.visibility = View.GONE
            layoutOverlayControls.visibility = View.GONE
        }
    }

    private fun setupButtons() {
        val btnPortrait = findViewById<Button>(R.id.btnPresetPortrait)
        val btnFullBody = findViewById<Button>(R.id.btnPresetFullBody)
        val btnLowAngle = findViewById<Button>(R.id.btnPresetLowAngle)
        val btnCinematic = findViewById<Button>(R.id.btnPresetCinematic)
        val btnSelfie = findViewById<Button>(R.id.btnPresetSelfie)
        val allPresetBtns = listOf(btnPortrait, btnFullBody, btnLowAngle, btnCinematic, btnSelfie)

        fun selectPreset(key: String, chosen: Button) {
            activePreset = presets[key]!!
            overlayView.targetNormX = activePreset.targetScreenX
            alignedStartTime = 0L

            for (b in allPresetBtns) {
                val active = b == chosen
                b.backgroundTintList = ColorStateList.valueOf(
                    if (active) Color.parseColor("#00FF88") else Color.parseColor("#232530")
                )
                b.setTextColor(if (active) Color.BLACK else Color.WHITE)
            }

            val targetLens = if (activePreset.preferFrontCamera)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            if (lensFacing != targetLens) {
                lensFacing = targetLens
                currentZoom = 1.0f
                startCamera()
            }
        }

        btnPortrait.setOnClickListener { selectPreset("Auto Portrait", btnPortrait) }
        btnFullBody.setOnClickListener { selectPreset("Full Body", btnFullBody) }
        btnLowAngle.setOnClickListener { selectPreset("Hero Low-Angle", btnLowAngle) }
        btnCinematic.setOnClickListener { selectPreset("Rule of Thirds", btnCinematic) }
        btnSelfie.setOnClickListener { selectPreset("Selfie / Vlog", btnSelfie) }

        findViewById<Button>(R.id.btnImportPose).setOnClickListener {
            pickReferenceImageLauncher.launch("image/*")
        }

        val btnPoseSilhouette = findViewById<Button>(R.id.btnPoseSilhouette)
        btnPoseSilhouette.setOnClickListener {
            poseGuideIndex = (poseGuideIndex + 1) % poseGuideNames.size
            overlayView.poseSilhouetteMode = poseGuideIndex
            btnPoseSilhouette.text = "🧍 ${poseGuideNames[poseGuideIndex]}"
            overlayView.invalidate()
        }

        val btnAspect = findViewById<Button>(R.id.btnAspectRatio)
        btnAspect.setOnClickListener {
            aspectIndex = (aspectIndex + 1) % aspectNames.size
            overlayView.aspectMode = aspectIndex
            btnAspect.text = "📐 ${aspectNames[aspectIndex]}"
            overlayView.invalidate()
        }

        val btnFilm = findViewById<Button>(R.id.btnFilmLook)
        btnFilm.setOnClickListener {
            filmIndex = (filmIndex + 1) % filmLooks.size
            val look = filmLooks[filmIndex]
            overlayView.filmTintColor = look.second
            btnFilm.text = "🎨 ${look.first}"
            overlayView.invalidate()
        }

        findViewById<Button>(R.id.btnApiKey).setOnClickListener { showApiKeyDialog() }

        val btnVoice = findViewById<Button>(R.id.btnVoiceToggle)
        btnVoice.setOnClickListener {
            voiceEnabled = !voiceEnabled
            btnVoice.text = if (voiceEnabled) "🔊 Voice" else "🔇 Muted"
            btnVoice.setTextColor(if (voiceEnabled) Color.parseColor("#00FF88") else Color.GRAY)
        }

        findViewById<Button>(R.id.btnAiCritique).setOnClickListener { requestCloudAiCritique(suggestMode = false) }
        findViewById<Button>(R.id.btnSuggestPoses).setOnClickListener { requestCloudAiCritique(suggestMode = true) }
        tvAiCritiqueBanner.setOnClickListener { tvAiCritiqueBanner.visibility = View.GONE }

        val btnAutoSnap = findViewById<Button>(R.id.btnToggleAutoSnap)
        btnAutoSnap.setOnClickListener {
            autoSnapEnabled = !autoSnapEnabled
            alignedStartTime = 0L
            overlayView.countdownText = ""
            btnAutoSnap.text = if (autoSnapEnabled) "Auto-Snap: ON" else "Auto-Snap: OFF"
            btnAutoSnap.backgroundTintList = ColorStateList.valueOf(
                if (autoSnapEnabled) Color.parseColor("#00695C") else Color.parseColor("#37474F")
            )
        }

        val btnFlip = findViewById<Button>(R.id.btnFlipCamera)
        btnFlip.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            currentZoom = 1.0f
            startCamera()
        }
        btnFlip.setOnLongClickListener {
            overlayView.showGrid = !overlayView.showGrid
            overlayView.invalidate()
            Toast.makeText(this, "Grid: ${if (overlayView.showGrid) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
            true
        }

        ivLastThumbnail.setOnClickListener {
            lastSavedPhotoUri?.let { uri ->
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            }
        }

        findViewById<Button>(R.id.btnCapture).setOnClickListener { takePhoto() }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = viewFinder.surfaceProvider
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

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

                camera?.let { cam ->
                    val cam2Control = Camera2CameraControl.from(cam.cameraControl)
                    val options = CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                        .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                        .setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
                        .build()
                    cam2Control.setCaptureRequestOptions(options)
                }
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

        latestFrameBitmap = imageProxy.toBitmap()

        val yBuffer = imageProxy.planes[0].buffer
        val data = ByteArray(yBuffer.remaining())
        yBuffer.get(data)
        var sum = 0L
        for (i in data.indices step 16) sum += (data[i].toInt() and 0xFF)
        val luminance = sum / (data.size / 16).coerceAtLeast(1)

        val rotation = imageProxy.imageInfo.rotationDegrees
        val image = InputImage.fromMediaImage(mediaImage, rotation)
        val effectiveW = if (rotation == 90 || rotation == 270) image.height else image.width
        val effectiveH = if (rotation == 90 || rotation == 270) image.width else image.height

        faceDetector.process(image).addOnSuccessListener { faces: List<Face> ->
            if (faces.isNotEmpty()) {
                val f = faces[0]
                val leftOpen = f.leftEyeOpenProbability ?: 1.0f
                val rightOpen = f.rightEyeOpenProbability ?: 1.0f
                isSubjectSmilingOrReady = (leftOpen > 0.45f && rightOpen > 0.45f)
            } else {
                isSubjectSmilingOrReady = true
            }
        }

        poseDetector.process(image)
            .addOnSuccessListener { pose: Pose ->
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

        overlayView.rollDegrees = currentRollDeg

        var lightLabel = "Balanced"
        if (now - lastHardwareAdjustTime > 350) {
            val expState = cam.cameraInfo.exposureState
            if (expState.isExposureCompensationSupported) {
                val range = expState.exposureCompensationRange
                val baseEv = when {
                    luminance < 75 -> (range.upper * 0.55).toInt().also { lightLabel = "Low-Light Boost" }
                    luminance > 205 -> (range.lower * 0.45).toInt().also { lightLabel = "Bright Highlight Fix" }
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
            tvAutoMetrics.text = "$deviceProfileSummary | $lightLabel"
            return
        }

        var minX = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var minY = Float.MAX_VALUE
        var maxY = Float.MIN_VALUE
        val normalizedPoints = mutableListOf<PointF>()
        var nosePoint: PointF? = null

        for (lm in landmarks) {
            if (lm.inFrameLikelihood > 0.55f) {
                var nx = lm.position.x / frameW
                val ny = lm.position.y / frameH
                if (lensFacing == CameraSelector.LENS_FACING_FRONT) nx = 1f - nx
                normalizedPoints.add(PointF(nx, ny))

                if (lm.landmarkType == PoseLandmark.NOSE) nosePoint = PointF(nx, ny)
                minX = min(minX, nx)
                maxX = max(maxX, nx)
                minY = min(minY, ny)
                maxY = max(maxY, ny)
            }
        }
        overlayView.posePoints = normalizedPoints

        if (nosePoint != null && now - lastFocusTime > 1600 && viewFinder.width > 0) {
            lastFocusTime = now
            val factory = viewFinder.meteringPointFactory
            val pt = factory.createPoint(nosePoint.x * viewFinder.width, nosePoint.y * viewFinder.height)
            val action = FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            cam.cameraControl.startFocusAndMetering(action)
        }

        val subjectHeightFill = (maxY - minY).coerceIn(0.05f, 1.0f)
        val subjectCenterX = (minX + maxX) / 2f
        val horizontalError = subjectCenterX - activePreset.targetScreenX
        val tiltError = currentPitchDeg - activePreset.idealPitchDeg

        if (now - lastHardwareAdjustTime > 350) {
            lastHardwareAdjustTime = now
            val maxZoom = cam.cameraInfo.zoomState.value?.maxZoomRatio ?: 4.0f
            val fillDiff = activePreset.targetSubjectFill - subjectHeightFill
            if (abs(fillDiff) > 0.08f) {
                currentZoom = (currentZoom + (fillDiff * 0.6f)).coerceIn(1.0f, maxZoom)
                cam.cameraControl.setZoomRatio(currentZoom)
            }
        }

        val isCentered = abs(horizontalError) < 0.08f
        val isAngleGood = abs(tiltError) < 7.0f
        val isLevelGood = abs(currentRollDeg) < 4.5f
        val isZoomGood = abs(activePreset.targetSubjectFill - subjectHeightFill) < 0.14f

        val (uiText, spokenText) = when {
            !isLevelGood -> "⚖ Level phone horizon" to "Level phone"
            horizontalError < -0.08f -> "⬅ Move camera LEFT" to "Move left"
            horizontalError > 0.08f -> "➡ Move camera RIGHT" to "Move right"
            tiltError < -7.0f -> "⬆ Tilt camera UP" to "Tilt up"
            tiltError > 7.0f -> "⬇ Tilt camera DOWN" to "Tilt down"
            subjectHeightFill > activePreset.targetSubjectFill + 0.14f && currentZoom <= 1.05f -> "🚶 Step back slightly" to "Step back"
            !isZoomGood -> "🔍 Auto-adjusting zoom..." to ""
            !isSubjectSmilingOrReady -> "👀 Open eyes & smile!" to "Smile"
            else -> "✨ Perfect! Hold steady" to "Hold steady"
        }

        if (voiceEnabled && spokenText.isNotEmpty() &&
            (spokenText != lastSpokenInstruction || now - lastSpokenTime > 3500)) {
            lastSpokenInstruction = spokenText
            lastSpokenTime = now
            tts?.speak(spokenText, TextToSpeech.QUEUE_FLUSH, null, "guide")
        }

        val allAligned = isCentered && isAngleGood && isLevelGood && isZoomGood && isSubjectSmilingOrReady
        if (allAligned && !overlayView.isAligned) {
            triggerAlignmentHaptic()
        }

        overlayView.offsetX = horizontalError
        overlayView.tiltErrorDeg = tiltError
        overlayView.isAligned = allAligned
        overlayView.guidanceText = uiText

        if (allAligned && autoSnapEnabled && !isCapturing) {
            if (alignedStartTime == 0L) alignedStartTime = now
            val elapsed = now - alignedStartTime
            when {
                elapsed < 650 -> overlayView.countdownText = "2"
                elapsed < 1300 -> overlayView.countdownText = "1"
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
        tvAutoMetrics.text = "${activePreset.name} | ${String.format("%.1f", currentZoom)}x | $lightLabel | $deviceProfileSummary"
    }

    private fun triggerAlignmentHaptic() {
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {}
    }

    private fun showApiKeyDialog() {
        val input = EditText(this).apply {
            hint = "Paste Gemini API Key (AIza...)"
            setText(loadEncryptedApiKey())
        }
        AlertDialog.Builder(this)
            .setTitle("Vijay's View • Cloud AI Key")
            .setMessage("Your API key is encrypted locally using Android Hardware Keystore (AES-256).")
            .setView(input)
            .setPositiveButton("Save Securely") { _, _ ->
                saveEncryptedApiKey(input.text.toString().trim())
                Toast.makeText(this, "API Key encrypted & saved!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestCloudAiCritique(suggestMode: Boolean) {
        val apiKey = loadEncryptedApiKey()
        if (apiKey.isEmpty()) {
            showApiKeyDialog()
            return
        }
        val bmp = latestFrameBitmap ?: return

        tvAiCritiqueBanner.visibility = View.VISIBLE
        tvAiCritiqueBanner.text = if (suggestMode)
            "💡 AI Director generating 3 tailored pose ideas..."
        else
            "✨ AI Coach analyzing pose, background & lighting..."

        photoSaveExecutor.execute {
            try {
                val scale = 512f / max(bmp.width, bmp.height)
                val scaled = Bitmap.createScaledBitmap(
                    bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true
                )
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 75, baos)
                val base64Img = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

                val prompt = if (suggestMode) {
                    "Looking at this scene and lighting, suggest 3 easy, flattering poses (numbered 1-3, max 35 words total) that any beginner can do right here."
                } else {
                    "You are an expert photographer directing '${activePreset.name}' mode. Give 2 short, concrete fixes (max 28 words total) for posture, head tilt, or background clutter."
                }

                val payload = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("parts", JSONArray()
                            .put(JSONObject().put("text", prompt))
                            .put(JSONObject().put("inline_data", JSONObject().apply {
                                put("mime_type", "image/jpeg")
                                put("data", base64Img)
                            }))
                        )
                    }))
                }

                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 10000
                    readTimeout = 15000
                    doOutput = true
                }
                conn.outputStream.use { it.write(payload.toString().toByteArray()) }

                val responseText = conn.inputStream.bufferedReader().readText()
                val advice = JSONObject(responseText)
                    .getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts")
                    .getJSONObject(0).getString("text").trim()

                runOnUiThread {
                    val prefix = if (suggestMode) "💡 Pose Ideas:\n" else "✨ AI Coach: "
                    tvAiCritiqueBanner.text = "$prefix$advice\n(Tap to dismiss)"
                    if (voiceEnabled) tts?.speak(advice, TextToSpeech.QUEUE_FLUSH, null, "coach")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    tvAiCritiqueBanner.text = "AI Coach unavailable: Check internet or API key. (Tap to dismiss)"
                }
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type == Sensor.TYPE_ACCELEROMETER) {
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            currentPitchDeg = Math.toDegrees(atan2(z.toDouble(), sqrt((x * x + y * y).toDouble()))).toFloat()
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

    private fun takePhoto() {
        val capture = imageCapture ?: return
        isCapturing = true

        capture.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(imageProxy: ImageProxy) {
                val rawBmp = imageProxy.toBitmap()
                val rotation = imageProxy.imageInfo.rotationDegrees
                imageProxy.close()

                photoSaveExecutor.execute {
                    val matrix = Matrix().apply {
                        postRotate(rotation.toFloat())
                        if (lensFacing == CameraSelector.LENS_FACING_FRONT) postScale(-1f, 1f)
                    }
                    val rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true)
                    val cropped = applyAspectCrop(rotated)
                    val graded = applyFilmColorGrade(cropped)
                    saveBitmapToGallery(graded)
                }
            }

            override fun onError(exc: ImageCaptureException) {
                isCapturing = false
                Toast.makeText(baseContext, "Capture error: ${exc.message}", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun applyAspectCrop(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        return when (aspectIndex) {
            1 -> {
                val targetH = min(h, (w * 4) / 3)
                Bitmap.createBitmap(src, 0, (h - targetH) / 2, w, targetH)
            }
            2 -> {
                val side = min(w, h)
                Bitmap.createBitmap(src, (w - side) / 2, (h - side) / 2, side, side)
            }
            3 -> {
                val targetW = min(w, (h * 9) / 16)
                Bitmap.createBitmap(src, (w - targetW) / 2, 0, targetW, h)
            }
            else -> src
        }
    }

    private fun applyFilmColorGrade(src: Bitmap): Bitmap {
        val colorMatrixValues = filmLooks[filmIndex].third ?: return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(colorMatrixValues))
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VijaysView_${activePreset.name}_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            lastSavedPhotoUri = uri
        }
        runOnUiThread {
            isCapturing = false
            ivLastThumbnail.setImageBitmap(bitmap)
            Toast.makeText(baseContext, "Saved via Vijay's View (${filmLooks[filmIndex].first})!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        tts?.shutdown()
        cameraExecutor.shutdown()
        photoSaveExecutor.shutdown()
        poseDetector.close()
        faceDetector.close()
    }
}
