package com.ferhatozcelik.jetpackcomposetemplate.ui.activitys
import android.Manifest
import android.annotation.SuppressLint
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
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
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
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

val IosYellow = Color(0xFFFFD60A)
val IosRed = Color(0xFFFF3B30)

data class AimbotResult(
    val centerX: Float,
    val centerY: Float,
    val boxW: Float,
    val boxH: Float,
    val label: String,
    val tip: String,
    val recommendedZoom: Float
)

data class AiGradeParams(
    val exposure: Float = 0f,
    val contrast: Float = 1.07f,
    val saturation: Float = 1.08f,
    val shadowLift: Float = 20f,
    val sharpen: Float = 0.55f,
    val note: String = "iPhone Smart HDR applied"
)

data class ApiResponse(val text: String?, val imageBytes: ByteArray?, val error: String?, val code: Int = 0)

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
                FramedIosCameraApp(initialPoseUri = sharedImageUri)
            }
        }
    }
}

@Composable
fun FramedIosCameraApp(initialPoseUri: Uri?) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("framed_prefs", Context.MODE_PRIVATE) }
    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var visionModel by remember { mutableStateOf(prefs.getString("vision_model", "gemini-helium") ?: "gemini-helium") }
    var imageModel by remember { mutableStateOf(prefs.getString("image_model", "gemini-nano-banana-3") ?: "gemini-nano-banana-3") }

    var hasCameraPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var hasAudioPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        hasCameraPerm = perms[Manifest.permission.CAMERA] == true || hasCameraPerm
        hasAudioPerm = perms[Manifest.permission.RECORD_AUDIO] == true || hasAudioPerm
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPerm || !hasAudioPerm) {
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    var capturedPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var capturedMode by remember { mutableStateOf("PHOTO") }

    if (!hasCameraPerm) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("Please allow Camera access.", color = Color.White)
        }
    } else if (capturedPhoto == null) {
        IosCameraScreen(
            initialPoseUri = initialPoseUri,
            hasAudioPerm = hasAudioPerm,
            apiKey = apiKey,
            visionModel = visionModel,
            imageModel = imageModel,
            onSaveSettings = { newKey, newVision, newImage ->
                apiKey = newKey.trim()
                visionModel = newVision
                imageModel = newImage
                prefs.edit()
                    .putString("gemini_api_key", apiKey)
                    .putString("vision_model", visionModel)
                    .putString("image_model", imageModel)
                    .apply()
            },
            onPhotoTaken = { bitmap, mode ->
                capturedPhoto = bitmap
                capturedMode = mode
            }
        )
    } else {
        EditorScreen(
            originalPhoto = capturedPhoto!!,
            captureMode = capturedMode,
            apiKey = apiKey,
            visionModel = visionModel,
            imageModel = imageModel,
            onRetake = { capturedPhoto = null }
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
fun IosCameraScreen(
    initialPoseUri: Uri?,
    hasAudioPerm: Boolean,
    apiKey: String,
    visionModel: String,
    imageModel: String,
    onSaveSettings: (String, String, String) -> Unit,
    onPhotoTaken: (Bitmap, String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // Target 12MP (4000x3000) to trigger clean 4-in-1 pixel binning & fast shutter
    val imageCapture = remember {
        val binned12MpStrategy = ResolutionStrategy(
            android.util.Size(4000, 3000),
            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
        )
        val resSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(binned12MpStrategy)
            .build()
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(98)
            .setResolutionSelector(resSelector)
            .build()
    }

    val videoCapture = remember {
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
            .build()
        VideoCapture.withOutput(recorder)
    }

    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    // Camera Modes & Controls
    val modes = listOf("VIDEO", "PHOTO", "PORTRAIT", "NIGHT", "SQUARE")
    var selectedMode by remember { mutableStateOf("PHOTO") }
    var useFrontCamera by remember { mutableStateOf(false) }
    var multiFrameHdr by remember { mutableStateOf(false) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var isCapturing by remember { mutableStateOf(false) }
    var captureBanner by remember { mutableStateOf("Capturing...") }
    var showAiDialog by remember { mutableStateOf(false) }

    // iPhone Focus Lock (AE/AF LOCK) + Live Exposure (Sun Slider)
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var isAeAfLocked by remember { mutableStateOf(false) }
    var evMin by remember { mutableIntStateOf(-12) }
    var evMax by remember { mutableIntStateOf(12) }
    var exposureFloat by remember { mutableFloatStateOf(0f) }
    var showBrightnessHud by remember { mutableStateOf(false) }

    // Sensors
    var currentYaw by remember { mutableFloatStateOf(0f) }
    var currentPitch by remember { mutableFloatStateOf(0f) }
    var currentRoll by remember { mutableFloatStateOf(0f) }

    // Pose Overlay
    var poseBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var poseAlpha by remember { mutableFloatStateOf(0.4f) }
    var poseScale by remember { mutableFloatStateOf(1f) }
    var poseRotation by remember { mutableFloatStateOf(0f) }
    var poseOffset by remember { mutableStateOf(Offset.Zero) }
    var poseLocked by remember { mutableStateOf(false) }

    // Aimbot
    var aimbotPhase by remember { mutableStateOf("IDLE") }
    var countdownNumber by remember { mutableIntStateOf(3) }
    var aimbotResult by remember { mutableStateOf<AimbotResult?>(null) }
    var anchorYaw by remember { mutableFloatStateOf(0f) }
    var anchorPitch by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            recordSeconds = 0
            while (isRecording) { delay(1000); recordSeconds++ }
        } else recordSeconds = 0
    }

    LaunchedEffect(initialPoseUri) {
        initialPoseUri?.let { uri ->
            try { context.contentResolver.openInputStream(uri)?.use { poseBitmap = BitmapFactory.decodeStream(it) } } catch (_: Exception) {}
        }
    }

    val posePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            context.contentResolver.openInputStream(it)?.use { stream ->
                poseBitmap = BitmapFactory.decodeStream(stream)
                poseScale = 1f; poseRotation = 0f; poseOffset = Offset.Zero; poseLocked = false
            }
        }
    }

    // Bind CameraX & read real hardware EV range
    LaunchedEffect(previewViewRef, useFrontCamera, selectedMode == "VIDEO") {
        val pv = previewViewRef ?: return@LaunchedEffect
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = pv.surfaceProvider }
            val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                cameraProvider.unbindAll()
                val bound = if (selectedMode == "VIDEO") {
                    cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, videoCapture)
                } else {
                    cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
                }
                camera = bound
                zoomRatio = 1f
                isAeAfLocked = false
                focusPoint = null
                val expState = bound.cameraInfo.exposureState
                if (expState.isExposureCompensationSupported) {
                    evMin = expState.exposureCompensationRange.lower
                    evMax = expState.exposureCompensationRange.upper
                    exposureFloat = 0f
                    bound.cameraControl.setExposureCompensationIndex(0)
                }
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))
    }

    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val rotMatrix = FloatArray(9); val remapped = FloatArray(9); val orientation = FloatArray(3)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.remapCoordinateSystem(rotMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
                SensorManager.getOrientation(remapped, orientation)
                currentYaw = Math.toDegrees(orientation[0].toDouble()).toFloat()
                currentPitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
                currentRoll = Math.toDegrees(orientation[2].toDouble()).toFloat()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (rotSensor != null) sensorManager.registerListener(listener, rotSensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    val liveBoxCenter: Offset? = aimbotResult?.let { res ->
        val dYaw = normalizeAngleDelta(currentYaw - anchorYaw)
        val dPitch = currentPitch - anchorPitch
        Offset((res.centerX - (dYaw / 55f)).coerceIn(0.1f, 0.9f), (res.centerY - (dPitch / 70f)).coerceIn(0.1f, 0.9f))
    }

    LaunchedEffect(liveBoxCenter, aimbotPhase) {
        if (aimbotPhase == "GUIDING" && liveBoxCenter != null && aimbotResult != null) {
            if (abs(liveBoxCenter.x - 0.5f) < 0.085f && abs(liveBoxCenter.y - 0.5f) < 0.095f) {
                aimbotPhase = "LOCKED"
                val targetZoom = aimbotResult!!.recommendedZoom.coerceIn(1f, 3f)
                zoomRatio = targetZoom
                camera?.cameraControl?.setZoomRatio(targetZoom)
            }
        }
    }

    val aspectRatioValue = when (selectedMode) {
        "SQUARE" -> 1f
        "VIDEO" -> 9f / 16f
        else -> 3f / 4f
    }

    if (showAiDialog) {
        var tempKey by remember { mutableStateOf(apiKey) }
        var tempVision by remember { mutableStateOf(visionModel) }
        var tempImage by remember { mutableStateOf(imageModel) }
        val visionOptions = listOf("gemini-helium", "gemini-3.5-flash-lite", "gemini-2.5-flash-lite")
        val imageOptions = listOf("gemini-nano-banana-3", "gemini-nano-banana-2.1")

        AlertDialog(
            onDismissRequest = { showAiDialog = false },
            title = { Text("AI Models & API Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = tempKey, onValueChange = { tempKey = it }, singleLine = true, label = { Text("Gemini API Key (AIza...)") })
                    Text("Vision / Auto-Grade (Auto-fallbacks on timeout):", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        visionOptions.forEach { m -> SmallChip(m.removePrefix("gemini-"), active = tempVision == m) { tempVision = m } }
                    }
                    Text("iPhone 18 Photo Enhance (Paid Billing Tier):", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        imageOptions.forEach { m -> SmallChip(m.removePrefix("gemini-"), active = tempImage == m) { tempImage = m } }
                    }
                }
            },
            confirmButton = { Button(onClick = { onSaveSettings(tempKey, tempVision, tempImage); showAiDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { showAiDialog = false }) { Text("Cancel") } }
        )
    }

    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {

        // 1. iPhone Minimal Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 38.dp, bottom = 10.dp, start = 14.dp, end = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isRecording) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(modifier = Modifier.background(IosRed, RoundedCornerShape(6.dp)).padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(String.format("%02d:%02d", recordSeconds / 60, recordSeconds % 60), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                IosTopIcon(
                    text = when (flashMode) { ImageCapture.FLASH_MODE_ON -> "⚡"; ImageCapture.FLASH_MODE_OFF -> "⚡✕"; else -> "⚡A" },
                    active = flashMode == ImageCapture.FLASH_MODE_ON
                ) {
                    flashMode = when (flashMode) {
                        ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                        else -> ImageCapture.FLASH_MODE_AUTO
                    }
                    imageCapture.flashMode = flashMode
                }

                // 3-Frame Real Computational HDR Toggle
                IosTopIcon(text = "3-HDR", active = multiFrameHdr) {
                    multiFrameHdr = !multiFrameHdr
                    if (multiFrameHdr) Toast.makeText(context, "3-Frame HDR ON: Hold steady for 1 sec when shooting", Toast.LENGTH_SHORT).show()
                }

                IosTopIcon(text = "☀️ ${exposureFloat.roundToInt()}", active = showBrightnessHud || exposureFloat != 0f) {
                    showBrightnessHud = !showBrightnessHud
                }

                IosTopIcon(text = if (poseBitmap == null) "+Pose" else if (poseLocked) "🔒" else "🔓", active = poseBitmap != null) {
                    if (poseBitmap == null) posePicker.launch("image/*") else poseLocked = !poseLocked
                }

                if (poseBitmap != null) {
                    IosTopIcon(text = "✕", active = false) { poseBitmap = null }
                }

                IosTopIcon(text = "🔑", active = apiKey.isNotBlank()) { showAiDialog = true }
            }
        }

        // 2. Main Viewfinder (Tap = Focus, Long-Press = AE/AF LOCK, Vertical Drag = Brightness ☀️)
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatioValue)
                    .clipToBounds()
                    .pointerInput(poseBitmap, poseLocked, camera) {
                        if (poseBitmap != null && !poseLocked) return@pointerInput
                        detectTapGestures(
                            onTap = { offset ->
                                val pv = previewViewRef ?: return@detectTapGestures
                                val cam = camera ?: return@detectTapGestures
                                val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                                // Keep focus active for 8s (doesn't snap back immediately)
                                val action = FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                    .setAutoCancelDuration(8, TimeUnit.SECONDS)
                                    .build()
                                cam.cameraControl.startFocusAndMetering(action)
                                focusPoint = offset
                                isAeAfLocked = false
                                showBrightnessHud = true
                            },
                            onLongPress = { offset ->
                                val pv = previewViewRef ?: return@detectTapGestures
                                val cam = camera ?: return@detectTapGestures
                                val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                                // True iPhone AE/AF LOCK (never auto-cancels until next tap)
                                val action = FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                    .disableAutoCancel()
                                    .build()
                                cam.cameraControl.startFocusAndMetering(action)
                                focusPoint = offset
                                isAeAfLocked = true
                                showBrightnessHud = true
                                Toast.makeText(context, "AE/AF LOCK", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    .pointerInput(poseBitmap, poseLocked, camera, evMin, evMax) {
                        if (poseBitmap != null && !poseLocked) return@pointerInput
                        detectVerticalDragGestures { _, dragAmount ->
                            val cam = camera ?: return@detectVerticalDragGestures
                            if (evMax <= evMin) return@detectVerticalDragGestures
                            // Drag UP = brighter, Drag DOWN = darker (just like iPhone sun slider)
                            val rangeSpan = (evMax - evMin).toFloat()
                            val delta = (-dragAmount / 280f) * rangeSpan
                            exposureFloat = (exposureFloat + delta).coerceIn(evMin.toFloat(), evMax.toFloat())
                            cam.cameraControl.setExposureCompensationIndex(exposureFloat.roundToInt())
                            showBrightnessHud = true
                        }
                    }
            ) {
                AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx -> PreviewView(ctx).also { previewViewRef = it } })

                // Ghost Pose Overlay
                poseBitmap?.let { bmp ->
                    val gestureMod = if (!poseLocked) {
                        Modifier.pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, rotation ->
                                poseScale = (poseScale * zoom).coerceIn(0.3f, 4f)
                                poseRotation += rotation; poseOffset += pan
                            }
                        }
                    } else Modifier

                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Pose",
                        contentScale = ContentScale.Fit,
                        alpha = poseAlpha,
                        modifier = Modifier.fillMaxSize().then(gestureMod).graphicsLayer(
                            scaleX = poseScale, scaleY = poseScale, rotationZ = poseRotation,
                            translationX = poseOffset.x, translationY = poseOffset.y
                        )
                    )
                }

                // Grid, Horizon Level, Aimbot Box, iPhone Focus Box + Vertical Sun Slider
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val gridColor = Color.White.copy(alpha = 0.25f)
                    drawLine(gridColor, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), 1f)
                    drawLine(gridColor, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), 1f)
                    drawLine(gridColor, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), 1f)
                    drawLine(gridColor, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), 1f)

                    val isLevel = abs(currentRoll) < 2.5f
                    val levelColor = if (isLevel) IosYellow else Color.White.copy(alpha = 0.65f)
                    val cx = size.width / 2; val cy = size.height / 2
                    val rad = Math.toRadians((-currentRoll).toDouble())
                    val dx = (48f * cos(rad)).toFloat(); val dy = (48f * sin(rad)).toFloat()
                    drawLine(levelColor, Offset(cx - dx, cy - dy), Offset(cx + dx, cy + dy), 3f)

                    if (aimbotPhase == "GUIDING" && liveBoxCenter != null && aimbotResult != null) {
                        val bw = (aimbotResult!!.boxW * size.width).coerceIn(size.width * 0.28f, size.width * 0.65f)
                        val bh = (aimbotResult!!.boxH * size.height).coerceIn(size.height * 0.28f, size.height * 0.65f)
                        val left = (liveBoxCenter.x * size.width - bw / 2f).coerceIn(8f, size.width - bw - 8f)
                        val top = (liveBoxCenter.y * size.height - bh / 2f).coerceIn(8f, size.height - bh - 8f)
                        drawRoundRect(IosYellow, Offset(left, top), Size(bw, bh), CornerRadius(22f, 22f), style = Stroke(5f))
                    }

                    // Classic iPhone Yellow Focus Square + Sun Brightness Track
                    focusPoint?.let { tap ->
                        val boxSize = if (isAeAfLocked) 84f else 74f
                        drawRect(IosYellow, Offset(tap.x - boxSize / 2, tap.y - boxSize / 2), Size(boxSize, boxSize), style = Stroke(if (isAeAfLocked) 4f else 3f))

                        // Vertical Sun Line right next to the focus box
                        val trackX = if (tap.x + boxSize / 2 + 34f < size.width - 16f) tap.x + boxSize / 2 + 26f else tap.x - boxSize / 2 - 26f
                        val trackTop = (tap.y - 75f).coerceAtLeast(20f)
                        val trackBottom = (tap.y + 75f).coerceAtMost(size.height - 20f)
                        drawLine(IosYellow.copy(alpha = 0.6f), Offset(trackX, trackTop), Offset(trackX, trackBottom), 2.5f)

                        val norm = if (evMax > evMin) (exposureFloat - evMin) / (evMax - evMin).toFloat() else 0.5f
                        val sunY = trackBottom - norm * (trackBottom - trackTop)
                        drawCircle(IosYellow, radius = 10f, center = Offset(trackX, sunY))
                    }
                }

                // Classic iPhone AE/AF LOCK Badge at top of viewfinder
                if (isAeAfLocked) {
                    Box(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                            .background(IosYellow, RoundedCornerShape(4.dp))
                            .clickable {
                                isAeAfLocked = false
                                focusPoint = null
                                camera?.cameraControl?.cancelFocusAndMetering()
                            }
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text("AE/AF LOCK  ✕", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (selectedMode == "PORTRAIT") {
                    Box(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                            .background(IosYellow, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("NATURAL LIGHT", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                if (aimbotPhase == "COUNTDOWN") {
                    Text(countdownNumber.toString(), color = Color.White, fontSize = 54.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
                }

                if (aimbotPhase != "IDLE") {
                    val msg = when (aimbotPhase) {
                        "COUNTDOWN" -> "Finding your shot..."
                        "LOCKED" -> "● ${aimbotResult?.label ?: "Locked"} — ${aimbotResult?.tip ?: ""}"
                        else -> {
                            val c = liveBoxCenter
                            if (c == null) "Framing..."
                            else when {
                                c.x - 0.5f > 0.085f -> "Move right →"
                                c.x - 0.5f < -0.085f -> "← Move left"
                                c.y - 0.5f < -0.095f -> "Tilt up ↑"
                                c.y - 0.5f > 0.095f -> "Tilt down ↓"
                                else -> "Hold steady..."
                            }
                        }
                    }
                    Box(
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 42.dp)
                            .background(Color.Black.copy(alpha = 0.68f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(msg, color = if (aimbotPhase == "LOCKED") Color(0xFF34C759) else IosYellow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Floating iPhone Circular Zoom Pills
                if (!useFrontCamera) {
                    Row(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(1f, 2f, 3f).forEach { z ->
                            val selected = abs(zoomRatio - z) < 0.15f
                            Box(
                                modifier = Modifier.size(if (selected) 36.dp else 28.dp).clip(CircleShape)
                                    .background(if (selected) Color.Black.copy(alpha = 0.7f) else Color.Transparent)
                                    .clickable { zoomRatio = z; camera?.cameraControl?.setZoomRatio(z) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(if (selected) "${z.toInt()}x" else "${z.toInt()}", color = if (selected) IosYellow else Color.White, fontSize = if (selected) 12.sp else 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                if (isCapturing) {
                    Box(
                        modifier = Modifier.align(Alignment.Center)
                            .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(18.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text(captureBanner, color = IosYellow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 3. Brightness Slider & Pose Transparency Slider
        if (poseBitmap != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pose", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.width(42.dp))
                Slider(value = poseAlpha, onValueChange = { poseAlpha = it }, valueRange = 0.1f..0.9f, modifier = Modifier.weight(1f))
            }
        }
        if (showBrightnessHud && evMax > evMin) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("☀️ EV", color = IosYellow, fontSize = 11.sp, modifier = Modifier.width(42.dp))
                Slider(
                    value = exposureFloat,
                    onValueChange = {
                        exposureFloat = it
                        camera?.cameraControl?.setExposureCompensationIndex(it.roundToInt())
                    },
                    valueRange = evMin.toFloat()..evMax.toFloat(),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 4. iPhone Mode Carousel
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp, horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally)
        ) {
            modes.forEach { mode ->
                val isSelected = selectedMode == mode
                Text(
                    text = mode,
                    color = if (isSelected) IosYellow else Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.clickable(enabled = !isRecording) { selectedMode = mode }
                )
            }
        }

        // 5. iPhone Bottom Shutter Row
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 34.dp, top = 4.dp, start = 32.dp, end = 32.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: ✨ Aimbot Button
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape)
                    .background(if (aimbotPhase != "IDLE") IosYellow else Color(0xFF1C1C1E))
                    .clickable(enabled = !isRecording && selectedMode != "VIDEO") {
                        if (aimbotPhase != "IDLE") {
                            aimbotPhase = "IDLE"; aimbotResult = null; zoomRatio = 1f
                            camera?.cameraControl?.setZoomRatio(1f)
                        } else {
                            scope.launch {
                                aimbotPhase = "COUNTDOWN"
                                val scanJob = launch {
                                    val snap = previewViewRef?.bitmap
                                    aimbotResult = if (snap != null) {
                                        withContext(Dispatchers.IO) {
                                            if (apiKey.isNotBlank()) callGeminiAimbot(apiKey, visionModel, snap)
                                            else fallbackLocalAimbot(snap)
                                        }
                                    } else null
                                }
                                for (i in 3 downTo 1) { countdownNumber = i; delay(650); if (aimbotPhase != "COUNTDOWN") return@launch }
                                scanJob.join()
                                if (aimbotPhase == "COUNTDOWN" && aimbotResult != null) {
                                    anchorYaw = currentYaw; anchorPitch = currentPitch; aimbotPhase = "GUIDING"
                                } else aimbotPhase = "IDLE"
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(when (aimbotPhase) { "IDLE" -> "✨"; "LOCKED" -> "↻"; else -> "✕" }, color = if (aimbotPhase != "IDLE") Color.Black else IosYellow, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            // Center: Double-Ring iPhone Shutter
            Box(
                modifier = Modifier.size(78.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape).padding(6.dp)
                    .clickable(enabled = !isCapturing) {
                        if (selectedMode == "VIDEO") {
                            if (isRecording) {
                                activeRecording?.stop(); activeRecording = null; isRecording = false
                            } else {
                                val cv = ContentValues().apply {
                                    put(MediaStore.Video.Media.DISPLAY_NAME, "Framed_VID_${System.currentTimeMillis()}.mp4")
                                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/FramedCamera")
                                }
                                val mediaOpts = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
                                var pending = videoCapture.output.prepareRecording(context, mediaOpts)
                                if (hasAudioPerm) pending = pending.withAudioEnabled()
                                isRecording = true
                                activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
                                    if (event is VideoRecordEvent.Finalize) {
                                        isRecording = false
                                        Toast.makeText(context, if (!event.hasError()) "Video saved to Gallery!" else "Video save error", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        } else {
                            // Photo / Portrait / Night / Square Capture (respects user's tapped/locked focus!)
                            isCapturing = true
                            scope.launch {
                                imageCapture.flashMode = flashMode
                                val useBurst = (multiFrameHdr || selectedMode == "NIGHT") && evMax > evMin
                                val finalBitmap = if (useBurst) {
                                    captureBanner = "Smart HDR: Merging 3 Exposures..."
                                    val baseEv = exposureFloat.roundToInt()
                                    val darkEv = (baseEv - ((evMax - evMin) / 4).coerceAtLeast(2)).coerceIn(evMin, evMax)
                                    val brightEv = (baseEv + ((evMax - evMin) / 4).coerceAtLeast(2)).coerceIn(evMin, evMax)

                                    val f1 = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                    camera?.cameraControl?.setExposureCompensationIndex(darkEv); delay(240)
                                    val f2 = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                    camera?.cameraControl?.setExposureCompensationIndex(brightEv); delay(240)
                                    val f3 = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                    camera?.cameraControl?.setExposureCompensationIndex(baseEv)

                                    withContext(Dispatchers.Default) {
                                        if (f1 != null && f2 != null && f3 != null) fuseHdrFrames(f1, f2, f3)
                                        else f1 ?: f2 ?: f3
                                    }
                                } else {
                                    captureBanner = "Developing 12MP Photo..."
                                    captureSingleFrame(context, imageCapture, aspectRatioValue)
                                }
                                isCapturing = false
                                if (finalBitmap != null) onPhotoTaken(finalBitmap, selectedMode)
                                else Toast.makeText(context, "Capture failed", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isRecording) 30.dp else 62.dp)
                        .clip(if (isRecording) RoundedCornerShape(8.dp) else CircleShape)
                        .background(if (selectedMode == "VIDEO") IosRed else Color.White)
                )
            }

            // Right: Flip Camera
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF1C1C1E))
                    .clickable(enabled = !isRecording) { useFrontCamera = !useFrontCamera },
                contentAlignment = Alignment.Center
            ) { Text("🔄", fontSize = 18.sp) }
        }
    }
}

suspend fun captureSingleFrame(context: Context, imageCapture: ImageCapture, aspectRatio: Float): Bitmap? {
    val file = File(context.cacheDir, "cap_${System.currentTimeMillis()}.jpg")
    val saved = suspendCancellableCoroutine<Boolean> { cont ->
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) { if (cont.isActive) cont.resume(true) }
                override fun onError(e: ImageCaptureException) { if (cont.isActive) cont.resume(false) }
            }
        )
    }
    if (!saved) { file.delete(); return null }
    return withContext(Dispatchers.IO) {
        val raw = decodeOrientedBitmap(file)
        file.delete()
        raw?.let { cropToAspectRatio(it, aspectRatio) }
    }
}

// True Multi-Frame Exposure Fusion (Mertens-style: keeps sky from dark shot, shadows from bright shot)
fun fuseHdrFrames(normal: Bitmap, dark: Bitmap, bright: Bitmap): Bitmap {
    val w = normal.width; val h = normal.height
    val dScaled = if (dark.width == w && dark.height == h) dark else Bitmap.createScaledBitmap(dark, w, h, true)
    val bScaled = if (bright.width == w && bright.height == h) bright else Bitmap.createScaledBitmap(bright, w, h, true)

    val pN = IntArray(w * h); val pD = IntArray(w * h); val pB = IntArray(w * h); val out = IntArray(w * h)
    normal.getPixels(pN, 0, w, 0, 0, w, h)
    dScaled.getPixels(pD, 0, w, 0, 0, w, h)
    bScaled.getPixels(pB, 0, w, 0, 0, w, h)

    // Precompute Gaussian well-exposedness weights (highest around mid-gray 0.5)
    val weightLut = FloatArray(256) { v ->
        val d = (v / 255f) - 0.5f
        exp(-(d * d) / 0.08f) + 0.05f
    }

    for (i in out.indices) {
        val cN = pN[i]; val cD = pD[i]; val cB = pB[i]
        val rN = (cN shr 16) and 0xFF; val gN = (cN shr 8) and 0xFF; val bN = cN and 0xFF
        val rD = (cD shr 16) and 0xFF; val gD = (cD shr 8) and 0xFF; val bD = cD and 0xFF
        val rB = (cB shr 16) and 0xFF; val gB = (cB shr 8) and 0xFF; val bB = cB and 0xFF

        val wN = weightLut[(rN + gN + bN) / 3] * 1.25f
        val wD = weightLut[(rD + gD + bD) / 3]
        val wB = weightLut[(rB + gB + bB) / 3]
        val wSum = wN + wD + wB

        val r = ((rN * wN + rD * wD + rB * wB) / wSum).roundToInt().coerceIn(0, 255)
        val g = ((gN * wN + gD * wD + gB * wB) / wSum).roundToInt().coerceIn(0, 255)
        val b = ((bN * wN + bD * wD + bB * wB) / wSum).roundToInt().coerceIn(0, 255)
        out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    if (dScaled != dark) dScaled.recycle()
    if (bScaled != bright) bScaled.recycle()
    dark.recycle(); bright.recycle()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, w, 0, 0, w, h) }
}

@Composable
fun IosTopIcon(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.clip(RoundedCornerShape(16.dp))
            .background(if (active) IosYellow.copy(alpha = 0.22f) else Color(0xFF1C1C1E))
            .clickable { onClick() }.padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (active) IosYellow else Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SmallChip(label: String, active: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick, shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (active) IosYellow else Color(0xFF262626), contentColor = if (active) Color.Black else Color.White),
        modifier = Modifier.height(34.dp)
    ) { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun EditorScreen(
    originalPhoto: Bitmap,
    captureMode: String,
    apiKey: String,
    visionModel: String,
    imageModel: String,
    onRetake: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var basePhoto by remember { mutableStateOf(originalPhoto) }
    var selectedLook by remember { mutableStateOf("IPHONE") }
    var addFrame by remember { mutableStateOf(false) }
    var portraitBokeh by remember { mutableStateOf(captureMode == "PORTRAIT") }
    var aiStatus by remember { mutableStateOf("iPhone Tone Curve & Deep Fusion Clarity active") }

    var exposureBoost by remember { mutableFloatStateOf(if (captureMode == "NIGHT") 10f else 0f) }
    var contrastBoost by remember { mutableFloatStateOf(1.05f) }
    var saturationBoost by remember { mutableFloatStateOf(1.06f) }
    var shadowLift by remember { mutableFloatStateOf(if (captureMode == "NIGHT") 34f else 18f) }
    var sharpenAmount by remember { mutableFloatStateOf(0.55f) }

    var processedPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    LaunchedEffect(basePhoto, shadowLift, sharpenAmount, portraitBokeh) {
        isProcessing = true
        processedPhoto = withContext(Dispatchers.Default) {
            val hdr = applyIphoneToneAndClarity(basePhoto, shadowLift, sharpenAmount)
            if (portraitBokeh) applyPortraitBokeh(hdr) else hdr
        }
        isProcessing = false
    }

    val activeBitmap = processedPhoto ?: basePhoto
    val combinedMatrix = buildCombinedMatrix(selectedLook, exposureBoost, contrastBoost, saturationBoost)

    Column(modifier = Modifier.fillMaxSize().background(Color.Black), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth()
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
            if (isProcessing) CircularProgressIndicator(color = IosYellow)
        }

        Text(aiStatus, color = IosYellow, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallChip("✨ Auto-Grade", active = true) {
                scope.launch {
                    isProcessing = true
                    aiStatus = "Auto-grading lighting & tone..."
                    val result = withContext(Dispatchers.IO) {
                        if (apiKey.isNotBlank()) {
                            val (cloud, _) = callGeminiAutoGrade(apiKey, visionModel, originalPhoto)
                            cloud ?: computeLocalAutoGrade(originalPhoto)
                        } else computeLocalAutoGrade(originalPhoto)
                    }
                    exposureBoost = result.exposure; contrastBoost = result.contrast
                    saturationBoost = result.saturation; shadowLift = result.shadowLift
                    sharpenAmount = result.sharpen
                    aiStatus = "✨ ${result.note}"
                    isProcessing = false
                }
            }
            SmallChip("🍌 Nano Banana 3") {
                if (apiKey.isBlank()) aiStatus = "Add Gemini API key (🔑) on camera screen first"
                else scope.launch {
                    isProcessing = true
                    aiStatus = "Enhancing with $imageModel..."
                    val res = withContext(Dispatchers.IO) { callNanoBananaEnhance(apiKey, imageModel, originalPhoto) }
                    if (res.imageBytes != null) {
                        val enhanced = BitmapFactory.decodeByteArray(res.imageBytes, 0, res.imageBytes.size)
                        if (enhanced != null) {
                            basePhoto = enhanced
                            shadowLift = 0f; sharpenAmount = 0.1f; exposureBoost = 0f; contrastBoost = 1.0f; saturationBoost = 1.0f
                            aiStatus = "🍌 Enhanced with $imageModel"
                        } else aiStatus = "Could not decode image"
                    } else {
                        aiStatus = if (res.code == 429) "HTTP 429: Nano Banana 3 needs paid billing (use ✨ Auto-Grade)"
                        else res.error ?: "Error from $imageModel"
                    }
                    isProcessing = false
                }
            }
            SmallChip(if (portraitBokeh) "✓ Bokeh" else "Bokeh", active = portraitBokeh) { portraitBokeh = !portraitBokeh }
            SmallChip(if (addFrame) "✓ Frame" else "Frame", active = addFrame) { addFrame = !addFrame }
        }

        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Light", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(46.dp))
            Slider(value = exposureBoost, onValueChange = { exposureBoost = it }, valueRange = -30f..35f, modifier = Modifier.weight(1f))
        }
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Punch", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(46.dp))
            Slider(value = contrastBoost, onValueChange = { contrastBoost = it }, valueRange = 0.85f..1.35f, modifier = Modifier.weight(1f))
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("IPHONE", "CLEAN", "ARCHIVE", "HARBOR", "GOLDEN", "MOODY", "B&W").forEach { look ->
                SmallChip(look, active = selectedLook == look) { selectedLook = look }
            }
        }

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
                colors = ButtonDefaults.buttonColors(containerColor = IosYellow, contentColor = Color.Black)
            ) { Text("✓ Save", fontWeight = FontWeight.Bold) }
        }
    }
}

// Instant On-Device Histogram Auto-Grade (never times out!)
fun computeLocalAutoGrade(src: Bitmap): AiGradeParams {
    val small = Bitmap.createScaledBitmap(src, 64, 64, true)
    val px = IntArray(64 * 64); small.getPixels(px, 0, 64, 0, 0, 64, 64); small.recycle()
    var sumLum = 0f; var darkCount = 0
    for (c in px) {
        val lum = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        sumLum += lum
        if (lum < 55f) darkCount++
    }
    val avg = sumLum / px.size
    val darkRatio = darkCount.toFloat() / px.size
    val expAdjust = ((122f - avg) * 0.28f).coerceIn(-16f, 22f)
    val shadow = (16f + darkRatio * 42f).coerceIn(12f, 44f)
    return AiGradeParams(
        exposure = expAdjust,
        contrast = if (avg < 85f) 1.05f else 1.09f,
        saturation = 1.08f,
        shadowLift = shadow,
        sharpen = 0.6f,
        note = "Smart HDR Auto-Grade applied"
    )
}

fun callWithFallback(apiKey: String, primaryModel: String, prompt: String, base64: String, expectImage: Boolean): ApiResponse {
    val modelsToTry = if (expectImage) listOf(primaryModel, "gemini-nano-banana-3", "gemini-nano-banana-2.1").distinct()
    else listOf(primaryModel, "gemini-helium", "gemini-3.5-flash-lite", "gemini-2.5-flash-lite").distinct()
    var lastRes = ApiResponse(null, null, "No models available")
    for (m in modelsToTry) {
        val res = postToGemini(apiKey, m, prompt, base64, expectImage)
        if (res.error == null) return res
        lastRes = res
        if (res.code == 503 || res.code == 429 || res.code == 0) {
            try { Thread.sleep(500) } catch (_: Exception) {}
            continue
        }
        break
    }
    return lastRes
}

fun callNanoBananaEnhance(apiKey: String, model: String, bitmap: Bitmap): ApiResponse {
    val base64 = bitmapToBase64(bitmap, 1024, 88)
    val prompt = "Enhance this photo to look like an iPhone 18 Pro Max 48MP ProRAW Smart HDR photograph with crisp optical sharpness and natural skin tones. Preserve 100% of the exact same subject, face, clothing, and background details unchanged."
    return callWithFallback(apiKey, model, prompt, base64, expectImage = true)
}

fun callGeminiAimbot(apiKey: String, model: String, bitmap: Bitmap): AimbotResult {
    val base64 = bitmapToBase64(bitmap, 384, 60)
    val prompt = """Find the single most aesthetic subject in this frame. Return ONLY JSON: {"box":[ymin,xmin,ymax,xmax],"label":"2-3 word subject","tip":"4-6 word lighting tip","zoom":1.6}"""
    val res = callWithFallback(apiKey, model, prompt, base64, expectImage = false)
    val text = res.text ?: return fallbackLocalAimbot(bitmap)
    return try {
        val json = JSONObject("{${text.substringAfter("{").substringBeforeLast("}")}}")
        val box = json.getJSONArray("box")
        val ymin = box.getInt(0) / 1000f; val xmin = box.getInt(1) / 1000f
        val ymax = box.getInt(2) / 1000f; val xmax = box.getInt(3) / 1000f
        AimbotResult(
            ((xmin + xmax) / 2f).coerceIn(0.15f, 0.85f), ((ymin + ymax) / 2f).coerceIn(0.15f, 0.85f),
            (xmax - xmin).coerceIn(0.28f, 0.65f), (ymax - ymin).coerceIn(0.28f, 0.65f),
            json.optString("label", "main subject"), json.optString("tip", "hold steady, great framing"),
            json.optDouble("zoom", 1.5).toFloat().coerceIn(1f, 2.8f)
        )
    } catch (_: Exception) { fallbackLocalAimbot(bitmap) }
}

fun callGeminiAutoGrade(apiKey: String, model: String, bitmap: Bitmap): Pair<AiGradeParams?, String?> {
    // Tiny 384px payload prevents mobile network timeouts!
    val base64 = bitmapToBase64(bitmap, 384, 60)
    val prompt = """Analyze this photo for iPhone 18 Pro Smart HDR look. Return ONLY JSON: {"exposure":5,"contrast":1.08,"saturation":1.08,"shadowLift":22,"sharpen":0.6,"note":"3-5 word summary"}"""
    val res = callWithFallback(apiKey, model, prompt, base64, expectImage = false)
    val text = res.text ?: return null to (res.error ?: "Empty response")
    return try {
        val json = JSONObject("{${text.substringAfter("{").substringBeforeLast("}")}}")
        AiGradeParams(
            json.optDouble("exposure", 4.0).toFloat().coerceIn(-25f, 30f),
            json.optDouble("contrast", 1.08).toFloat().coerceIn(0.9f, 1.25f),
            json.optDouble("saturation", 1.08).toFloat().coerceIn(0.95f, 1.3f),
            json.optDouble("shadowLift", 22.0).toFloat().coerceIn(0f, 50f),
            json.optDouble("sharpen", 0.6).toFloat().coerceIn(0.2f, 0.85f),
            json.optString("note", "AI iPhone Smart HDR applied")
        ) to null
    } catch (e: Exception) { null to "Parse error" }
}
fun postToGemini(apiKey: String, model: String, prompt: String, base64Jpeg: String, expectImage: Boolean): ApiResponse {
    return try {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; setRequestProperty("Content-Type", "application/json")
            connectTimeout = 15000; readTimeout = if (expectImage) 45000 else 20000; doOutput = true
        }
        val payload = JSONObject().put(
            "contents", JSONArray().put(
                JSONObject().put(
                    "parts", JSONArray()
                        .put(JSONObject().put("text", prompt))
                        .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", base64Jpeg)))
                )
            )
        )
        if (expectImage) payload.put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
        conn.outputStream.use { it.write(payload.toString().toByteArray()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            val msg = try { JSONObject(body).getJSONObject("error").getString("message") } catch (_: Exception) { body.take(90) }
            return ApiResponse(null, null, "HTTP $code ($model): $msg", code)
        }
        val parts = JSONObject(body).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        var outText: String? = null; var outImage: ByteArray? = null
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.has("text")) outText = p.getString("text")
            val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
            if (inline != null && inline.has("data")) outImage = Base64.decode(inline.getString("data"), Base64.DEFAULT)
        }
        ApiResponse(outText, outImage, if (expectImage && outImage == null) "No image returned" else null, code)
    } catch (e: Exception) {
        ApiResponse(null, null, "Network timeout", 0)
    }
}

// iPhone-Style Filmic S-Curve (protects bright skies, lifts shadows) + Edge-Preserving Deep Fusion Clarity
fun applyIphoneToneAndClarity(src: Bitmap, shadowLift: Float, sharpenAmount: Float): Bitmap {
    val w = src.width; val h = src.height; val pixels = IntArray(w * h); val out = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)

    val lut = IntArray(256) { i ->
        val x = i / 255f
        val lifted = (x + (shadowLift / 255f) * (1f - x).pow(2.4f)).coerceIn(0f, 1f)
        val sCurve = lifted * lifted * (3f - 2f * lifted)
        val blended = lifted * 0.72f + sCurve * 0.28f
        (blended * 255f).roundToInt().coerceIn(0, 255)
    }

    for (i in pixels.indices) {
        val c = pixels[i]
        pixels[i] = (0xFF shl 24) or (lut[(c shr 16) and 0xFF] shl 16) or (lut[(c shr 8) and 0xFF] shl 8) or lut[c and 0xFF]
    }
    System.arraycopy(pixels, 0, out, 0, pixels.size)

    for (y in 1 until h - 1) {
        val row = y * w
        for (x in 1 until w - 1) {
            val idx = row + x
            val c = pixels[idx]; val t = pixels[idx - w]; val b = pixels[idx + w]; val l = pixels[idx - 1]; val r = pixels[idx + 1]
            val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
            val avgR = (((t shr 16) and 0xFF) + ((b shr 16) and 0xFF) + ((l shr 16) and 0xFF) + ((r shr 16) and 0xFF)) shr 2
            val avgG = (((t shr 8) and 0xFF) + ((b shr 8) and 0xFF) + ((l shr 8) and 0xFF) + ((r shr 8) and 0xFF)) shr 2
            val avgB = ((t and 0xFF) + (b and 0xFF) + (l and 0xFF) + (r and 0xFF)) shr 2
            val dr = cr - avgR; val dg = cg - avgG; val db = cb - avgB
            val nr = if (abs(dr) > 5) (cr + dr * sharpenAmount).roundToInt().coerceIn(0, 255) else cr
            val ng = if (abs(dg) > 5) (cg + dg * sharpenAmount).roundToInt().coerceIn(0, 255) else cg
            val nb = if (abs(db) > 5) (cb + db * sharpenAmount).roundToInt().coerceIn(0, 255) else cb
            out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, w, 0, 0, w, h) }
}

fun applyPortraitBokeh(src: Bitmap): Bitmap {
    val w = src.width; val h = src.height
    val tiny = Bitmap.createScaledBitmap(src, (w / 14).coerceAtLeast(16), (h / 14).coerceAtLeast(16), true)
    val blurred = Bitmap.createScaledBitmap(tiny, w, h, true); tiny.recycle()
    val sharpLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val sharpCanvas = AndroidCanvas(sharpLayer)
    sharpCanvas.drawBitmap(src, 0f, 0f, null)
    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        shader = RadialGradient(w / 2f, h * 0.45f, minOf(w, h) * 0.58f, intArrayOf(AndroidColor.BLACK, AndroidColor.BLACK, AndroidColor.TRANSPARENT), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
    }
    sharpCanvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
    val out = blurred.copy(Bitmap.Config.ARGB_8888, true)
    AndroidCanvas(out).drawBitmap(sharpLayer, 0f, 0f, null)
    blurred.recycle(); sharpLayer.recycle()
    return out
}

fun fallbackLocalAimbot(bitmap: Bitmap): AimbotResult {
    val small = Bitmap.createScaledBitmap(bitmap, 48, 64, true)
    val w = small.width; val h = small.height; val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
    var bestScore = -1f; var bestX = w / 2; var bestY = h / 2
    for (gy in 1..6) for (gx in 1..4) {
        var score = 0f
        for (y in gy * 8 until (gy + 1) * 8 - 1) for (x in gx * 8 until (gx + 1) * 8 - 1) {
            val p = px[y * w + x]; val pr = px[y * w + x + 1]; val pd = px[(y + 1) * w + x]
            val l = ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
            val lr = ((pr shr 16) and 0xFF) + ((pr shr 8) and 0xFF) + (pr and 0xFF)
            val ld = ((pd shr 16) and 0xFF) + ((pd shr 8) and 0xFF) + (pd and 0xFF)
            score += abs(l - lr) + abs(l - ld)
        }
        if (score > bestScore) { bestScore = score; bestX = gx * 8 + 4; bestY = gy * 8 + 4 }
    }
    small.recycle()
    return AimbotResult((bestX.toFloat() / w).coerceIn(0.2f, 0.8f), (bestY.toFloat() / h).coerceIn(0.2f, 0.8f), 0.44f, 0.44f, "key subject", "steady shot, tap shutter", 1.5f)
}

fun decodeOrientedBitmap(file: File): Bitmap? {
    val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
    val exif = ExifInterface(file.absolutePath)
    val rot = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
    }
    if (rot == 0f) return bmp
    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
    bmp.recycle(); return rotated
}

fun cropToAspectRatio(src: Bitmap, targetRatio: Float): Bitmap {
    val srcRatio = src.width.toFloat() / src.height.toFloat()
    val (cropW, cropH) = if (srcRatio > targetRatio) (src.height * targetRatio).roundToInt() to src.height else src.width to (src.width / targetRatio).roundToInt()
    val x = ((src.width - cropW) / 2).coerceAtLeast(0); val y = ((src.height - cropH) / 2).coerceAtLeast(0)
    val cropped = Bitmap.createBitmap(src, x, y, cropW.coerceAtMost(src.width - x), cropH.coerceAtMost(src.height - y))
    if (cropped != src) src.recycle()
    return cropped
}

fun buildCombinedMatrix(look: String, brightness: Float, contrast: Float, saturation: Float): FloatArray {
    val base = when (look) {
        "IPHONE" -> floatArrayOf(1.04f, 0f, 0f, 0f, 3f, 0f, 1.02f, 0f, 0f, 1f, 0f, 0f, 0.98f, 0f, -2f, 0f, 0f, 0f, 1f, 0f)
        "GOLDEN" -> floatArrayOf(1.13f, 0f, 0f, 0f, 10f, 0f, 1.05f, 0f, 0f, 4f, 0f, 0f, 0.87f, 0f, -10f, 0f, 0f, 0f, 1f, 0f)
        "ARCHIVE" -> floatArrayOf(1.06f, 0.04f, 0f, 0f, 8f, 0f, 1.02f, 0.02f, 0f, 6f, 0f, 0.04f, 0.91f, 0f, 10f, 0f, 0f, 0f, 1f, 0f)
        "HARBOR" -> floatArrayOf(0.95f, 0f, 0f, 0f, -4f, 0f, 1.02f, 0f, 0f, 2f, 0f, 0f, 1.11f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)
        "MOODY" -> floatArrayOf(0.91f, 0f, 0f, 0f, -8f, 0f, 0.96f, 0f, 0f, -4f, 0f, 0f, 1.06f, 0f, 4f, 0f, 0f, 0f, 1f, 0f)
        "B&W" -> floatArrayOf(0.33f, 0.59f, 0.11f, 0f, 0f, 0.33f, 0.59f, 0.11f, 0f, 0f, 0.33f, 0.59f, 0.11f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        else -> floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
    }
    val m = AndroidColorMatrix(base)
    if (look != "B&W") m.postConcat(AndroidColorMatrix().apply { setSaturation(saturation) })
    val offset = (-128f * contrast + 128f) + brightness
    m.postConcat(AndroidColorMatrix(floatArrayOf(contrast, 0f, 0f, 0f, offset, 0f, contrast, 0f, 0f, offset, 0f, 0f, contrast, 0f, offset, 0f, 0f, 0f, 1f, 0f)))
    return m.array
}

fun renderFinalBitmap(source: Bitmap, matrixValues: FloatArray, addWhiteFrame: Boolean): Bitmap {
    val border = if (addWhiteFrame) (source.width * 0.045f).roundToInt() else 0
    val bottomExtra = if (addWhiteFrame) (source.width * 0.08f).roundToInt() else 0
    val out = Bitmap.createBitmap(source.width + border * 2, source.height + border * 2 + bottomExtra, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(out)
    if (addWhiteFrame) canvas.drawColor(AndroidColor.WHITE)
    canvas.drawBitmap(source, border.toFloat(), border.toFloat(), Paint().apply {
        colorFilter = ColorMatrixColorFilter(AndroidColorMatrix(matrixValues)); isFilterBitmap = true
    })
    return out
}

fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Framed_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FramedCamera")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return try {
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0); resolver.update(uri, values, null, null)
        }
        true
    } catch (_: Exception) { false }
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
    var d = delta; while (d > 180f) d -= 360f; while (d < -180f) d += 360f; return d
}


