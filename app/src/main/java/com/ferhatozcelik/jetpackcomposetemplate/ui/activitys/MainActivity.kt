package com.ferhatozcelik.jetpackcomposetemplate.ui.activitys
import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix as AndroidColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

data class AimbotResult(
    val centerX: Float, // 0..1
    val centerY: Float, // 0..1
    val boxW: Float,    // 0..1
    val boxH: Float,    // 0..1
    val label: String,
    val tip: String,
    val recommendedZoom: Float
)

data class AiGradeParams(
    val exposure: Float = 0f,
    val contrast: Float = 1.06f,
    val saturation: Float = 1.08f,
    val warmth: Float = 4f,
    val shadowLift: Float = 22f,
    val sharpen: Float = 0.55f,
    val note: String = "Balanced iPhone-style clarity"
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedImageUri: Uri? = if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        } else null

        setContent {
            MaterialTheme {
                FramedProApp(initialPoseUri = sharedImageUri)
            }
        }
    }
}

@Composable
fun FramedProApp(initialPoseUri: Uri?) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("framed_prefs", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    var capturedPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var capturedNightMode by remember { mutableStateOf(false) }

    if (!hasPermission) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("Please allow camera access.", color = Color.White)
        }
    } else if (capturedPhoto == null) {
        CameraScreen(
            initialPoseUri = initialPoseUri,
            apiKey = apiKey,
            onSaveApiKey = { newKey ->
                apiKey = newKey.trim()
                prefs.edit().putString("gemini_api_key", apiKey).apply()
            },
            onPhotoTaken = { bitmap, isNight ->
                capturedPhoto = bitmap
                capturedNightMode = isNight
            }
        )
    } else {
        EditorScreen(
            originalPhoto = capturedPhoto!!,
            isNightCapture = capturedNightMode,
            apiKey = apiKey,
            onRetake = { capturedPhoto = null }
        )
    }
}

@Composable
fun CameraScreen(
    initialPoseUri: Uri?,
    apiKey: String,
    onSaveApiKey: (String) -> Unit,
    onPhotoTaken: (Bitmap, Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // Full-Resolution Hardware JPEG Capture (Fixes Blurry Photos)
    val imageCapture = remember {
        val resSelector = ResolutionSelector.Builder()
            .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            .build()
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(100)
            .setResolutionSelector(resSelector)
            .build()
    }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    // Camera States
    var captureProfile by remember { mutableStateOf("Smart HDR") } // Smart HDR / Night+ / Standard
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var aspectRatioLabel by remember { mutableStateOf("3:4") }
    var exposureIndex by remember { mutableFloatStateOf(0f) }
    var isCapturing by remember { mutableStateOf(false) }
    var showApiDialog by remember { mutableStateOf(false) }

    // Orientation Sensor States (Yaw, Pitch, Roll in degrees)
    var currentYaw by remember { mutableFloatStateOf(0f) }
    var currentPitch by remember { mutableFloatStateOf(0f) }
    var currentRoll by remember { mutableFloatStateOf(0f) }

    // Tap-to-Focus
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }

    // Pose Overlay States
    var poseBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var poseAlpha by remember { mutableFloatStateOf(0.4f) }
    var poseScale by remember { mutableFloatStateOf(1f) }
    var poseRotation by remember { mutableFloatStateOf(0f) }
    var poseOffset by remember { mutableStateOf(Offset.Zero) }
    var poseLocked by remember { mutableStateOf(false) }

    // Video-Style Aimbot States
    // Phases: "IDLE", "COUNTDOWN", "GUIDING", "LOCKED"
    var aimbotPhase by remember { mutableStateOf("IDLE") }
    var countdownNumber by remember { mutableIntStateOf(3) }
    var aimbotResult by remember { mutableStateOf<AimbotResult?>(null) }
    var anchorYaw by remember { mutableFloatStateOf(0f) }
    var anchorPitch by remember { mutableFloatStateOf(0f) }

    // Load shared Pinterest/Gallery image
    LaunchedEffect(initialPoseUri) {
        initialPoseUri?.let { uri ->
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    poseBitmap = BitmapFactory.decodeStream(stream)
                }
            } catch (_: Exception) {}
        }
    }

    val posePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            context.contentResolver.openInputStream(it)?.use { stream ->
                poseBitmap = BitmapFactory.decodeStream(stream)
                poseScale = 1f; poseRotation = 0f; poseOffset = Offset.Zero; poseLocked = false
            }
        }
    }

    // Bind CameraX cleanly (no unsupported extension toasts)
    LaunchedEffect(previewViewRef) {
        val pv = previewViewRef ?: return@LaunchedEffect
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = pv.surfaceProvider
            }
            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture
                )
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))
    }

    // Rotation Vector Sensor for smooth 3D Aimbot Tracking + Horizon Level
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val rotMatrix = FloatArray(9)
        val remapped = FloatArray(9)
        val orientation = FloatArray(3)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.remapCoordinateSystem(
                    rotMatrix,
                    SensorManager.AXIS_X,
                    SensorManager.AXIS_Z,
                    remapped
                )
                SensorManager.getOrientation(remapped, orientation)
                currentYaw = Math.toDegrees(orientation[0].toDouble()).toFloat()
                currentPitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
                currentRoll = Math.toDegrees(orientation[2].toDouble()).toFloat()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (rotSensor != null) {
            sensorManager.registerListener(listener, rotSensor, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { sensorManager.unregisterListener(listener) }
    }

    // Compute live shifted Aimbot Box position as user pans/tilts the phone
    val liveBoxCenter: Offset? = aimbotResult?.let { res ->
        val dYaw = normalizeAngleDelta(currentYaw - anchorYaw)
        val dPitch = currentPitch - anchorPitch
        // Approx 55 deg horizontal FOV, 70 deg vertical FOV
        val shiftedX = (res.centerX - (dYaw / 55f)).coerceIn(0.1f, 0.9f)
        val shiftedY = (res.centerY - (dPitch / 70f)).coerceIn(0.1f, 0.9f)
        Offset(shiftedX, shiftedY)
    }

    // Auto-Lock & Auto-Zoom when user centers the yellow box (just like the video)
    LaunchedEffect(liveBoxCenter, aimbotPhase) {
        if (aimbotPhase == "GUIDING" && liveBoxCenter != null && aimbotResult != null) {
            val dx = liveBoxCenter.x - 0.5f
            val dy = liveBoxCenter.y - 0.5f
            if (abs(dx) < 0.085f && abs(dy) < 0.095f) {
                aimbotPhase = "LOCKED"
                val targetZoom = aimbotResult!!.recommendedZoom.coerceIn(1f, 3f)
                zoomRatio = targetZoom
                camera?.cameraControl?.setZoomRatio(targetZoom)
            }
        }
    }

    val guidanceText = when (aimbotPhase) {
        "COUNTDOWN" -> "Finding your shot..."
        "GUIDING" -> {
            val c = liveBoxCenter
            if (c == null) "Framing..."
            else {
                val dx = c.x - 0.5f
                val dy = c.y - 0.5f
                when {
                    dx > 0.085f -> "Move your phone right →"
                    dx < -0.085f -> "← Move your phone left"
                    dy < -0.095f -> "Tilt your phone up ↑"
                    dy > 0.095f -> "Tilt your phone down ↓"
                    else -> "Framing your shot..."
                }
            }
        }
        "LOCKED" -> aimbotResult?.tip ?: "Framing your shot..."
        else -> "Tap ✨ to scan a new scene"
    }

    val aspectRatioValue = when (aspectRatioLabel) {
        "1:1" -> 1f
        "4:5" -> 4f / 5f
        "3:4" -> 3f / 4f
        else -> 9f / 16f
    }

    val flashLabel = when (flashMode) {
        ImageCapture.FLASH_MODE_ON -> "⚡On"
        ImageCapture.FLASH_MODE_OFF -> "⚡Off"
        else -> "⚡Auto"
    }

    if (showApiDialog) {
        var tempKey by remember { mutableStateOf(apiKey) }
        AlertDialog(
            onDismissRequest = { showApiDialog = false },
            title = { Text("Gemini AI Key (Free)") },
            text = {
                Column {
                    Text(
                        "Paste your Gemini API key from aistudio.google.com to power ✨ Aimbot scene detection & AI iPhone-style color grading.",
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = tempKey,
                        onValueChange = { tempKey = it },
                        singleLine = true,
                        label = { Text("AIza...") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onSaveApiKey(tempKey)
                    showApiDialog = false
                    Toast.makeText(context, "API Key saved!", Toast.LENGTH_SHORT).show()
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showApiDialog = false }) { Text("Cancel") }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {

        // Viewfinder Container
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(aspectRatioValue)
                .clipToBounds()
                .pointerInput(poseBitmap, poseLocked) {
                    detectTapGestures { offset ->
                        val pv = previewViewRef ?: return@detectTapGestures
                        val cam = camera ?: return@detectTapGestures
                        val point = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        cam.cameraControl.startFocusAndMetering(action)
                        focusTapOffset = offset
                        scope.launch {
                            delay(900)
                            focusTapOffset = null
                        }
                    }
                }
        ) {
            // 1. Live Camera
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx -> PreviewView(ctx).also { previewViewRef = it } }
            )

            // 2. Ghost Pose Overlay
            poseBitmap?.let { bmp ->
                val gestureMod = if (!poseLocked) {
                    Modifier.pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, rotation ->
                            poseScale = (poseScale * zoom).coerceIn(0.3f, 4f)
                            poseRotation += rotation
                            poseOffset += pan
                        }
                    }
                } else Modifier

                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Pose Overlay",
                    contentScale = ContentScale.Fit,
                    alpha = poseAlpha,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(gestureMod)
                        .graphicsLayer(
                            scaleX = poseScale,
                            scaleY = poseScale,
                            rotationZ = poseRotation,
                            translationX = poseOffset.x,
                            translationY = poseOffset.y
                        )
                )
            }

            // 3. Grid, Horizon, Aimbot Yellow Box & Focus Ring
            Canvas(modifier = Modifier.fillMaxSize()) {
                val gridColor = Color.White.copy(alpha = 0.28f)
                drawLine(gridColor, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), 1.5f)
                drawLine(gridColor, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), 1.5f)
                drawLine(gridColor, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), 1.5f)
                drawLine(gridColor, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), 1.5f)

                // Horizon Level Line
                val isLevel = abs(currentRoll) < 2.5f
                val levelColor = if (isLevel) Color(0xFF4CAF50) else Color.White.copy(alpha = 0.75f)
                val cx = size.width / 2
                val cy = size.height / 2
                val rad = Math.toRadians((-currentRoll).toDouble())
                val dx = (55f * cos(rad)).toFloat()
                val dy = (55f * sin(rad)).toFloat()
                drawLine(levelColor, Offset(cx - dx, cy - dy), Offset(cx + dx, cy + dy), 4f)

                // Aimbot Yellow Target Box (during GUIDING phase)
                if (aimbotPhase == "GUIDING" && liveBoxCenter != null && aimbotResult != null) {
                    val bw = (aimbotResult!!.boxW * size.width).coerceIn(size.width * 0.28f, size.width * 0.65f)
                    val bh = (aimbotResult!!.boxH * size.height).coerceIn(size.height * 0.28f, size.height * 0.65f)
                    val left = (liveBoxCenter.x * size.width - bw / 2f).coerceIn(8f, size.width - bw - 8f)
                    val top = (liveBoxCenter.y * size.height - bh / 2f).coerceIn(8f, size.height - bh - 8f)

                    drawRoundRect(
                        color = Color(0xFFFFD54F),
                        topLeft = Offset(left, top),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(24f, 24f),
                        style = Stroke(width = 6f)
                    )
                }

                // Focus Ring
                focusTapOffset?.let { tap ->
                    drawCircle(Color(0xFFFFD54F), radius = 44f, center = tap, style = Stroke(width = 3f))
                }
            }

            // Countdown Number (3..2..1) in center like the video
            if (aimbotPhase == "COUNTDOWN") {
                Text(
                    text = countdownNumber.toString(),
                    color = Color.White,
                    fontSize = 54.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            // Subject Label Badge (Yellow while guiding, Green dot pill when locked)
            if ((aimbotPhase == "GUIDING" || aimbotPhase == "LOCKED") && aimbotResult != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(top = 64.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (aimbotPhase == "LOCKED") "● ${aimbotResult!!.label}" else aimbotResult!!.label,
                        color = if (aimbotPhase == "LOCKED") Color(0xFF4CAF50) else Color(0xFFFFD54F),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (isCapturing) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Text("Developing Sharp Photo...", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }

        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 38.dp, start = 10.dp, end = 10.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SmallChip(aspectRatioLabel) {
                aspectRatioLabel = when (aspectRatioLabel) {
                    "3:4" -> "4:5"
                    "4:5" -> "1:1"
                    "1:1" -> "9:16"
                    else -> "3:4"
                }
            }
            SmallChip(captureProfile, active = captureProfile != "Standard") {
                captureProfile = when (captureProfile) {
                    "Smart HDR" -> "Night+"
                    "Night+" -> "Standard"
                    else -> "Smart HDR"
                }
            }
            SmallChip(flashLabel, active = flashMode == ImageCapture.FLASH_MODE_ON) {
                flashMode = when (flashMode) {
                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                    ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                    else -> ImageCapture.FLASH_MODE_AUTO
                }
                imageCapture.flashMode = flashMode
            }
            SmallChip(if (apiKey.isBlank()) "🔑 AI Key" else "🔑 AI On", active = apiKey.isNotBlank()) {
                showApiDialog = true
            }
            SmallChip("+ Pose") { posePicker.launch("image/*") }
            if (poseBitmap != null) {
                SmallChip(if (poseLocked) "🔒Lock" else "🔓Move", active = poseLocked) { poseLocked = !poseLocked }
                SmallChip("✕") { poseBitmap = null }
            }
        }

        // Bottom Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.72f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Aimbot Status Text
            Text(
                text = guidanceText,
                color = when (aimbotPhase) {
                    "LOCKED" -> Color(0xFF4CAF50)
                    "GUIDING", "COUNTDOWN" -> Color(0xFFFFD54F)
                    else -> Color.LightGray
                },
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )

            Spacer(Modifier.height(8.dp))

            // Zoom Pills (shows exact auto-zoom like 1.6x when locked)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val zoomOptions = listOf(1f, 1.5f, 2f, 3f)
                zoomOptions.forEach { z ->
                    val isSelected = abs(zoomRatio - z) < 0.08f
                    val label = if (z == 1.5f) "1.5x" else "${z.toInt()}x"
                    SmallChip(label, active = isSelected) {
                        zoomRatio = z
                        camera?.cameraControl?.setZoomRatio(z)
                    }
                }
                if (zoomOptions.none { abs(zoomRatio - it) < 0.08f }) {
                    SmallChip(String.format("%.1fx", zoomRatio), active = true) {}
                }
            }

            if (poseBitmap != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Pose", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(38.dp))
                    Slider(value = poseAlpha, onValueChange = { poseAlpha = it }, valueRange = 0.1f..0.9f, modifier = Modifier.weight(1f))
                }
            }

            val evRange = camera?.cameraInfo?.exposureState?.exposureCompensationRange
            if (evRange != null && evRange.lower < evRange.upper) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("EV", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(38.dp))
                    Slider(
                        value = exposureIndex,
                        onValueChange = {
                            exposureIndex = it
                            camera?.cameraControl?.setExposureCompensationIndex(it.toInt())
                        },
                        valueRange = evRange.lower.toFloat()..evRange.upper.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // Shutter Row
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.size(52.dp))

                // Shutter Button (Focuses first, then saves full-res hardware JPEG)
                Button(
                    enabled = !isCapturing,
                    onClick = {
                        isCapturing = true
                        scope.launch {
                            // Lock center focus briefly before capture to prevent blur
                            previewViewRef?.let { pv ->
                                val centerPt = pv.meteringPointFactory.createPoint(pv.width / 2f, pv.height / 2f)
                                val focusAction = FocusMeteringAction.Builder(centerPt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).build()
                                camera?.cameraControl?.startFocusAndMetering(focusAction)
                                delay(220)
                            }
                            val tempFile = File(context.cacheDir, "capture_${System.currentTimeMillis()}.jpg")
                            val outputOpts = ImageCapture.OutputFileOptions.Builder(tempFile).build()
                            imageCapture.flashMode = flashMode
                            imageCapture.takePicture(
                                outputOpts,
                                ContextCompat.getMainExecutor(context),
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                        scope.launch {
                                            val bmp = withContext(Dispatchers.IO) {
                                                val raw = decodeOrientedBitmap(tempFile)
                                                tempFile.delete()
                                                raw?.let { cropToAspectRatio(it, aspectRatioValue) }
                                            }
                                            isCapturing = false
                                            if (bmp != null) {
                                                onPhotoTaken(bmp, captureProfile == "Night+")
                                            } else {
                                                Toast.makeText(context, "Decode failed", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    override fun onError(exception: ImageCaptureException) {
                                        isCapturing = false
                                        Toast.makeText(context, "Capture failed", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    modifier = Modifier.size(72.dp).border(3.dp, Color.Gray, CircleShape)
                ) {}

                // Right Action Button: ✨ Start / ✕ Cancel / ↻ Reset
                Button(
                    onClick = {
                        if (aimbotPhase != "IDLE") {
                            aimbotPhase = "IDLE"
                            aimbotResult = null
                            zoomRatio = 1f
                            camera?.cameraControl?.setZoomRatio(1f)
                        } else {
                            scope.launch {
                                aimbotPhase = "COUNTDOWN"
                                val scanJob = launch {
                                    val snapshot = previewViewRef?.bitmap
                                    val found = if (snapshot != null) {
                                        withContext(Dispatchers.IO) {
                                            if (apiKey.isNotBlank()) callGeminiAimbot(apiKey, snapshot)
                                            else fallbackLocalAimbot(snapshot)
                                        }
                                    } else null
                                    aimbotResult = found
                                }
                                for (i in 3 downTo 1) {
                                    countdownNumber = i
                                    delay(700)
                                    if (aimbotPhase != "COUNTDOWN") return@launch
                                }
                                scanJob.join()
                                if (aimbotPhase == "COUNTDOWN" && aimbotResult != null) {
                                    anchorYaw = currentYaw
                                    anchorPitch = currentPitch
                                    aimbotPhase = "GUIDING"
                                } else {
                                    aimbotPhase = "IDLE"
                                }
                            }
                        }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (aimbotPhase == "IDLE") Color(0xFFFFD54F) else Color(0xFF2B2B2B),
                        contentColor = if (aimbotPhase == "IDLE") Color.Black else Color(0xFFFFD54F)
                    ),
                    modifier = Modifier.size(52.dp)
                ) {
                    val icon = when (aimbotPhase) {
                        "IDLE" -> "✨"
                        "LOCKED" -> "↻"
                        else -> "✕"
                    }
                    Text(icon, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun SmallChip(label: String, active: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (active) Color(0xFFFFD54F) else Color(0xAA262626),
            contentColor = if (active) Color.Black else Color.White
        ),
        modifier = Modifier.height(34.dp)
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun EditorScreen(
    originalPhoto: Bitmap,
    isNightCapture: Boolean,
    apiKey: String,
    onRetake: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedLook by remember { mutableStateOf("CLEAN") }
    var addFrame by remember { mutableStateOf(false) }
    var aiNote by remember { mutableStateOf(if (isNightCapture) "Night+ Smart HDR active" else "Smart HDR Clarity active") }

    // Grading parameters (can be auto-tuned by Gemini AI)
    var exposureBoost by remember { mutableFloatStateOf(if (isNightCapture) 12f else 0f) }
    var contrastBoost by remember { mutableFloatStateOf(1.06f) }
    var saturationBoost by remember { mutableFloatStateOf(1.06f) }
    var shadowLift by remember { mutableFloatStateOf(if (isNightCapture) 38f else 18f) }
    var sharpenAmount by remember { mutableFloatStateOf(0.55f) }

    var processedPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    // Apply Software Smart HDR (shadow recovery) + Real-Pixel Sharpening
    LaunchedEffect(originalPhoto, shadowLift, sharpenAmount) {
        isProcessing = true
        processedPhoto = withContext(Dispatchers.Default) {
            applySmartHdrAndClarity(originalPhoto, shadowLift, sharpenAmount)
        }
        isProcessing = false
    }

    val activeBitmap = processedPhoto ?: originalPhoto
    val combinedMatrix = buildCombinedMatrix(selectedLook, exposureBoost, contrastBoost, saturationBoost)

    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(if (addFrame) 18.dp else 0.dp)
                .background(if (addFrame) Color.White else Color.Black)
                .padding(if (addFrame) 12.dp else 0.dp),
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = activeBitmap.asImageBitmap(),
                contentDescription = "Edited Photo",
                contentScale = ContentScale.Fit,
                colorFilter = ColorFilter.colorMatrix(ColorMatrix(combinedMatrix)),
                modifier = Modifier.fillMaxSize()
            )
            if (isProcessing) {
                CircularProgressIndicator(color = Color(0xFFFFD54F))
            }
        }

        Text(aiNote, color = Color(0xFFFFD54F), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))

        // Action Chips: AI iPhone Auto-Grade + Frame
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            SmallChip("✨ AI iPhone Enhance", active = true) {
                if (apiKey.isBlank()) {
                    Toast.makeText(context, "Add your free Gemini API key (🔑) on the camera screen first!", Toast.LENGTH_LONG).show()
                } else {
                    scope.launch {
                        isProcessing = true
                        aiNote = "AI analyzing lighting & colors..."
                        val params = withContext(Dispatchers.IO) { callGeminiAutoGrade(apiKey, originalPhoto) }
                        if (params != null) {
                            exposureBoost = params.exposure
                            contrastBoost = params.contrast
                            saturationBoost = params.saturation
                            shadowLift = params.shadowLift
                            sharpenAmount = params.sharpen
                            aiNote = "✨ ${params.note}"
                        } else {
                            aiNote = "AI request failed — check API key/internet"
                        }
                        isProcessing = false
                    }
                }
            }
            SmallChip(if (addFrame) "✓ Frame" else "Frame", active = addFrame) { addFrame = !addFrame }
        }

        // Light & Sharpness Sliders
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Light", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(46.dp))
            Slider(value = exposureBoost, onValueChange = { exposureBoost = it }, valueRange = -30f..35f, modifier = Modifier.weight(1f))
        }
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Punch", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(46.dp))
            Slider(value = contrastBoost, onValueChange = { contrastBoost = it }, valueRange = 0.85f..1.35f, modifier = Modifier.weight(1f))
        }

        // Film Looks Strip (matching video)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("CLEAN", "ARCHIVE", "HARBOR", "GOLDEN", "MOODY", "B&W").forEach { look ->
                SmallChip(look, active = selectedLook == look) { selectedLook = look }
            }
        }

        // Delete & Yellow ✓ Save Buttons
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 26.dp, start = 20.dp, end = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onRetake) { Text("Delete", color = Color.LightGray) }
            Button(
                enabled = !isProcessing,
                onClick = {
                    scope.launch {
                        isProcessing = true
                        val saved = withContext(Dispatchers.Default) {
                            val finalBmp = renderFinalBitmap(activeBitmap, combinedMatrix, addFrame)
                            saveBitmapToGallery(context, finalBmp)
                        }
                        isProcessing = false
                        Toast.makeText(context, if (saved) "Saved to Gallery!" else "Save failed", Toast.LENGTH_SHORT).show()
                        if (saved) onRetake()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD54F), contentColor = Color.Black)
            ) {
                Text("✓ Save", fontWeight = FontWeight.Bold)
            }
        }
    }
}

// =========================================================================
// GEMINI AI FUNCTIONS (Aimbot Scene Scanner + iPhone-Style Auto Color Grade)
// =========================================================================

fun callGeminiAimbot(apiKey: String, bitmap: Bitmap): AimbotResult {
    return try {
        val base64 = bitmapToBase64(bitmap, 512, 70)
        val prompt = """
            You are an expert mobile photography director. Find the single most aesthetic subject or sub-composition inside this camera frame.
            Return ONLY valid JSON with no markdown:
            {"box":[ymin,xmin,ymax,xmax],"label":"2 to 3 word subject","tip":"short 4-6 word lighting/composition tip","zoom":1.6}
            Coordinates in box must be integers 0 to 1000. zoom must be between 1.0 and 2.5.
        """.trimIndent()
        val text = postToGemini(apiKey, prompt, base64) ?: return fallbackLocalAimbot(bitmap)
        val clean = text.substringAfter("{").substringBeforeLast("}")
        val json = JSONObject("{$clean}")
        val box = json.getJSONArray("box")
        val ymin = box.getInt(0) / 1000f
        val xmin = box.getInt(1) / 1000f
        val ymax = box.getInt(2) / 1000f
        val xmax = box.getInt(3) / 1000f
        AimbotResult(
            centerX = ((xmin + xmax) / 2f).coerceIn(0.15f, 0.85f),
            centerY = ((ymin + ymax) / 2f).coerceIn(0.15f, 0.85f),
            boxW = (xmax - xmin).coerceIn(0.28f, 0.65f),
            boxH = (ymax - ymin).coerceIn(0.28f, 0.65f),
            label = json.optString("label", "main subject"),
            tip = json.optString("tip", "hold steady, great framing"),
            recommendedZoom = json.optDouble("zoom", 1.5).toFloat().coerceIn(1f, 2.8f)
        )
    } catch (_: Exception) {
        fallbackLocalAimbot(bitmap)
    }
}

fun callGeminiAutoGrade(apiKey: String, bitmap: Bitmap): AiGradeParams? {
    return try {
        val base64 = bitmapToBase64(bitmap, 512, 75)
        val prompt = """
            Analyze this smartphone photo's lighting, shadows, contrast, and color balance to make it look like a crisp, natural iPhone 16 Pro Smart HDR photo without over-editing.
            Return ONLY valid JSON with no markdown:
            {"exposure":5,"contrast":1.08,"saturation":1.10,"shadowLift":25,"sharpen":0.6,"note":"3-5 word summary"}
            Ranges: exposure (-20 to 25), contrast (0.95 to 1.25), saturation (0.95 to 1.30), shadowLift (0 to 50), sharpen (0.3 to 0.85).
        """.trimIndent()
        val text = postToGemini(apiKey, prompt, base64) ?: return null
        val clean = text.substringAfter("{").substringBeforeLast("}")
        val json = JSONObject("{$clean}")
        AiGradeParams(
            exposure = json.optDouble("exposure", 4.0).toFloat().coerceIn(-25f, 30f),
            contrast = json.optDouble("contrast", 1.08).toFloat().coerceIn(0.9f, 1.3f),
            saturation = json.optDouble("saturation", 1.1).toFloat().coerceIn(0.9f, 1.35f),
            shadowLift = json.optDouble("shadowLift", 22.0).toFloat().coerceIn(0f, 55f),
            sharpen = json.optDouble("sharpen", 0.6).toFloat().coerceIn(0.2f, 0.9f),
            note = json.optString("note", "iPhone Smart HDR applied")
        )
    } catch (_: Exception) {
        null
    }
}

fun postToGemini(apiKey: String, prompt: String, base64Jpeg: String): String? {
    val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        setRequestProperty("Content-Type", "application/json")
        connectTimeout = 12000
        readTimeout = 15000
        doOutput = true
    }
    val payload = JSONObject().put(
        "contents", JSONArray().put(
            JSONObject().put(
                "parts", JSONArray()
                    .put(JSONObject().put("text", prompt))
                    .put(
                        JSONObject().put(
                            "inline_data", JSONObject()
                                .put("mime_type", "image/jpeg")
                                .put("data", base64Jpeg)
                        )
                    )
            )
        )
    )
    conn.outputStream.use { it.write(payload.toString().toByteArray()) }
    if (conn.responseCode !in 200..299) return null
    val body = conn.inputStream.bufferedReader().use { it.readText() }
    val root = JSONObject(body)
    return root.getJSONArray("candidates")
        .getJSONObject(0)
        .getJSONObject("content")
        .getJSONArray("parts")
        .getJSONObject(0)
        .getString("text")
}

fun fallbackLocalAimbot(bitmap: Bitmap): AimbotResult {
    val small = Bitmap.createScaledBitmap(bitmap, 48, 64, true)
    val w = small.width; val h = small.height
    val px = IntArray(w * h)
    small.getPixels(px, 0, w, 0, 0, w, h)
    var bestScore = -1f; var bestX = w / 2; var bestY = h / 2
    for (gy in 1..6) {
        for (gx in 1..4) {
            var score = 0f
            for (y in gy * 8 until (gy + 1) * 8 - 1) {
                for (x in gx * 8 until (gx + 1) * 8 - 1) {
                    val p = px[y * w + x]; val pr = px[y * w + x + 1]; val pd = px[(y + 1) * w + x]
                    val l = ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
                    val lr = ((pr shr 16) and 0xFF) + ((pr shr 8) and 0xFF) + (pr and 0xFF)
                    val ld = ((pd shr 16) and 0xFF) + ((pd shr 8) and 0xFF) + (pd and 0xFF)
                    score += abs(l - lr) + abs(l - ld)
                }
            }
            if (score > bestScore) { bestScore = score; bestX = gx * 8 + 4; bestY = gy * 8 + 4 }
        }
    }
    small.recycle()
    return AimbotResult(
        centerX = (bestX.toFloat() / w).coerceIn(0.2f, 0.8f),
        centerY = (bestY.toFloat() / h).coerceIn(0.2f, 0.8f),
        boxW = 0.44f, boxH = 0.44f,
        label = "key subject",
        tip = "steady shot, tap shutter",
        recommendedZoom = 1.5f
    )
}

// =========================================================================
// IMAGE PROCESSING (Full-Res Orientation, Software Smart HDR, Clarity)
// =========================================================================

fun decodeOrientedBitmap(file: File): Bitmap? {
    val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
    val exif = ExifInterface(file.absolutePath)
    val rot = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    if (rot == 0f) return bmp
    val m = Matrix().apply { postRotate(rot) }
    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    bmp.recycle()
    return rotated
}

fun cropToAspectRatio(src: Bitmap, targetRatio: Float): Bitmap {
    val srcRatio = src.width.toFloat() / src.height.toFloat()
    val (cropW, cropH) = if (srcRatio > targetRatio) {
        (src.height * targetRatio).roundToInt() to src.height
    } else {
        src.width to (src.width / targetRatio).roundToInt()
    }
    val x = ((src.width - cropW) / 2).coerceAtLeast(0)
    val y = ((src.height - cropH) / 2).coerceAtLeast(0)
    val cropped = Bitmap.createBitmap(src, x, y, cropW.coerceAtMost(src.width - x), cropH.coerceAtMost(src.height - y))
    if (cropped != src) src.recycle()
    return cropped
}

// Software Smart HDR (lifts dark shadows without blowing highlights) + Edge-Preserving Clarity
fun applySmartHdrAndClarity(src: Bitmap, shadowLift: Float, sharpenAmount: Float): Bitmap {
    val w = src.width; val h = src.height
    val pixels = IntArray(w * h)
    val out = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)

    // Precompute shadow-lift LUT (preserves highlights, boosts dark areas cleanly)
    val lut = IntArray(256) { i ->
        val norm = i / 255f
        val lift = (shadowLift / 255f) * (1f - norm).pow(2.2f)
        ((norm + lift) * 255f).roundToInt().coerceIn(0, 255)
    }

    for (i in pixels.indices) {
        val c = pixels[i]
        val r = lut[(c shr 16) and 0xFF]
        val g = lut[(c shr 8) and 0xFF]
        val b = lut[c and 0xFF]
        pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    System.arraycopy(pixels, 0, out, 0, pixels.size)

    // Unsharp mask with noise threshold (sharpens real edges, ignores flat noise)
    val threshold = 6
    for (y in 1 until h - 1) {
        val row = y * w
        for (x in 1 until w - 1) {
            val idx = row + x
            val c = pixels[idx]; val t = pixels[idx - w]; val b = pixels[idx + w]
            val l = pixels[idx - 1]; val r = pixels[idx + 1]

            val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
            val avgR = (((t shr 16) and 0xFF) + ((b shr 16) and 0xFF) + ((l shr 16) and 0xFF) + ((r shr 16) and 0xFF)) shr 2
            val avgG = (((t shr 8) and 0xFF) + ((b shr 8) and 0xFF) + ((l shr 8) and 0xFF) + ((r shr 8) and 0xFF)) shr 2
            val avgB = ((t and 0xFF) + (b and 0xFF) + (l and 0xFF) + (r and 0xFF)) shr 2

            val dr = cr - avgR; val dg = cg - avgG; val db = cb - avgB
            val nr = if (abs(dr) > threshold) (cr + dr * sharpenAmount).roundToInt().coerceIn(0, 255) else cr
            val ng = if (abs(dg) > threshold) (cg + dg * sharpenAmount).roundToInt().coerceIn(0, 255) else cg
            val nb = if (abs(db) > threshold) (cb + db * sharpenAmount).roundToInt().coerceIn(0, 255) else cb

            out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }
    val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    result.setPixels(out, 0, w, 0, 0, w, h)
    return result
}

fun buildCombinedMatrix(look: String, brightness: Float, contrast: Float, saturation: Float): FloatArray {
    val base = when (look) {
        "GOLDEN" -> floatArrayOf(1.13f, 0f, 0f, 0f, 10f, 0f, 1.05f, 0f, 0f, 4f, 0f, 0f, 0.87f, 0f, -10f, 0f, 0f, 0f, 1f, 0f)
        "ARCHIVE" -> floatArrayOf(1.06f, 0.04f, 0f, 0f, 8f, 0f, 1.02f, 0.02f, 0f, 6f, 0f, 0.04f, 0.91f, 0f, 10f, 0f, 0f, 0f, 1f, 0f)
        "HARBOR" -> floatArrayOf(0.95f, 0f, 0f, 0f, -4f, 0f, 1.02f, 0f, 0f, 2f, 0f, 0f, 1.11f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)
        "MOODY" -> floatArrayOf(0.91f, 0f, 0f, 0f, -8f, 0f, 0.96f, 0f, 0f, -4f, 0f, 0f, 1.06f, 0f, 4f, 0f, 0f, 0f, 1f, 0f)
        "B&W" -> floatArrayOf(0.33f, 0.59f, 0.11f, 0f, 0f, 0.33f, 0.59f, 0.11f, 0f, 0f, 0.33f, 0.59f, 0.11f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        else -> floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
    }
    val m = AndroidColorMatrix(base)
    if (look != "B&W") {
        val sat = AndroidColorMatrix().apply { setSaturation(saturation) }
        m.postConcat(sat)
    }
    val offset = (-128f * contrast + 128f) + brightness
    m.postConcat(
        AndroidColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, offset,
                0f, contrast, 0f, 0f, offset,
                0f, 0f, contrast, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
    return m.array
}

fun renderFinalBitmap(source: Bitmap, matrixValues: FloatArray, addWhiteFrame: Boolean): Bitmap {
    val border = if (addWhiteFrame) (source.width * 0.045f).roundToInt() else 0
    val bottomExtra = if (addWhiteFrame) (source.width * 0.08f).roundToInt() else 0
    val out = Bitmap.createBitmap(source.width + border * 2, source.height + border * 2 + bottomExtra, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(out)
    if (addWhiteFrame) canvas.drawColor(AndroidColor.WHITE)
    val paint = Paint().apply {
        colorFilter = ColorMatrixColorFilter(AndroidColorMatrix(matrixValues))
        isFilterBitmap = true
    }
    canvas.drawBitmap(source, border.toFloat(), border.toFloat(), paint)
    return out
}

fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    val filename = "Framed_${System.currentTimeMillis()}.jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FramedCamera")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return try {
        resolver.openOutputStream(uri)?.use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 98, stream)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        true
    } catch (_: Exception) {
        false
    }
}

fun bitmapToBase64(bitmap: Bitmap, maxDim: Int, quality: Int): String {
    val scale = minOf(maxDim.toFloat() / bitmap.width, maxDim.toFloat() / bitmap.height, 1f)
    val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true)
    val baos = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
    scaled.recycle()
    return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
}

fun normalizeAngleDelta(delta: Float): Float {
    var d = delta
    while (d > 180f) d -= 360f
    while (d < -180f) d += 360f
    return d
}
