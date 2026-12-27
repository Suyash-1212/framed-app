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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.*

val IosYellow = Color(0xFFFFD60A)
val IosRed = Color(0xFFFF3B30)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedImageUri: Uri? = if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        } else null

        setContent { MaterialTheme { FramedIphoneCameraApp(initialPoseUri = sharedImageUri) } }
    }
}

@Composable
fun FramedIphoneCameraApp(initialPoseUri: Uri?) {
    val context = LocalContext.current
    var hasCameraPerm by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var hasAudioPerm by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
        hasCameraPerm = perms[Manifest.permission.CAMERA] == true || hasCameraPerm
        hasAudioPerm = perms[Manifest.permission.RECORD_AUDIO] == true || hasAudioPerm
    }
    LaunchedEffect(Unit) {
        if (!hasCameraPerm || !hasAudioPerm) permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    var viewerBitmap by remember { mutableStateOf<Bitmap?>(null) }

    if (!hasCameraPerm) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("Please allow Camera access.", color = Color.White)
        }
    } else if (viewerBitmap != null) {
        FullScreenPhotoViewer(bitmap = viewerBitmap!!, onClose = { viewerBitmap = null })
    } else {
        IosDirectCameraScreen(
            initialPoseUri = initialPoseUri,
            hasAudioPerm = hasAudioPerm,
            onOpenLastPhoto = { viewerBitmap = it }
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
fun IosDirectCameraScreen(
    initialPoseUri: Uri?,
    hasAudioPerm: Boolean,
    onOpenLastPhoto: (Bitmap) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val modes = listOf("VIDEO", "PHOTO", "PORTRAIT", "NIGHT", "SQUARE")
    var selectedMode by remember { mutableStateOf("PHOTO") }

    // Adaptive Resolution: 12MP pixel-binning for Night, Highest MP for Daylight
    val imageCapture = remember(selectedMode == "NIGHT") {
        val strategy = if (selectedMode == "NIGHT") {
            ResolutionStrategy(android.util.Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
        } else {
            ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
        }
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(98)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(strategy).build())
            .build()
    }

    val videoCapture = remember {
        VideoCapture.withOutput(Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HIGHEST)).build())
    }

    var activeRecording by remember { mutableStateOf<Recording?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    var useFrontCamera by remember { mutableStateOf(false) }
    var smartHdrBurst by remember { mutableStateOf(true) } // Default ON for iPhone sky protection
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }

    // Smooth Animated Zoom State (like iPhone 15 video)
    val animatedZoom = remember { Animatable(1f) }
    var maxHardwareZoom by remember { mutableFloatStateOf(5f) }
    var showZoomDial by remember { mutableStateOf(false) }
    var zoomAnimJob by remember { mutableStateOf<Job?>(null) }

    // Focus Lock (AE/AF LOCK) + Live Exposure (Sun Slider)
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var isAeAfLocked by remember { mutableStateOf(false) }
    var evMin by remember { mutableIntStateOf(-12) }
    var evMax by remember { mutableIntStateOf(12) }
    var exposureFloat by remember { mutableFloatStateOf(-1f) } // Slight highlight-safe default
    var showShutterFlash by remember { mutableStateOf(false) }
    var isProcessingBg by remember { mutableStateOf(false) }
    var lastSavedThumb by remember { mutableStateOf<Bitmap?>(null) }

    // Horizon Level
    var currentRoll by remember { mutableFloatStateOf(0f) }

    // Pose Overlay
    var poseBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var poseAlpha by remember { mutableFloatStateOf(0.4f) }
    var poseScale by remember { mutableFloatStateOf(1f) }
    var poseRotation by remember { mutableFloatStateOf(0f) }
    var poseOffset by remember { mutableStateOf(Offset.Zero) }
    var poseLocked by remember { mutableStateOf(false) }

    fun smoothZoomTo(target: Float) {
        val clamped = target.coerceIn(1f, maxHardwareZoom)
        zoomAnimJob?.cancel()
        zoomAnimJob = scope.launch {
            animatedZoom.animateTo(
                targetValue = clamped,
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
            ) {
                camera?.cameraControl?.setZoomRatio(value)
            }
        }
    }

    fun setInstantZoom(target: Float) {
        val clamped = target.coerceIn(1f, maxHardwareZoom)
        zoomAnimJob?.cancel()
        scope.launch {
            animatedZoom.snapTo(clamped)
            camera?.cameraControl?.setZoomRatio(clamped)
        }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) { recordSeconds = 0; while (isRecording) { delay(1000); recordSeconds++ } } else recordSeconds = 0
    }
    LaunchedEffect(initialPoseUri) {
        initialPoseUri?.let { uri -> try { context.contentResolver.openInputStream(uri)?.use { poseBitmap = BitmapFactory.decodeStream(it) } } catch (_: Exception) {} }
    }
    val posePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { context.contentResolver.openInputStream(it)?.use { s -> poseBitmap = BitmapFactory.decodeStream(s); poseScale = 1f; poseRotation = 0f; poseOffset = Offset.Zero; poseLocked = false } }
    }

    // Bind CameraX
    LaunchedEffect(previewViewRef, useFrontCamera, selectedMode == "VIDEO", imageCapture) {
        val pv = previewViewRef ?: return@LaunchedEffect
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = pv.surfaceProvider }
            val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                provider.unbindAll()
                val bound = if (selectedMode == "VIDEO") provider.bindToLifecycle(lifecycleOwner, selector, preview, videoCapture)
                else provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
                camera = bound
                maxHardwareZoom = (bound.cameraInfo.zoomState.value?.maxZoomRatio ?: 5f).coerceIn(2f, 10f)
                scope.launch { animatedZoom.snapTo(1f) }
                isAeAfLocked = false
                focusPoint = null
                val expState = bound.cameraInfo.exposureState
                if (expState.isExposureCompensationSupported) {
                    evMin = expState.exposureCompensationRange.lower
                    evMax = expState.exposureCompensationRange.upper
                    // Apply -1 EV highlight-protection bias in daylight to stop blown-out white skies
                    val defaultEv = if (selectedMode == "NIGHT") 0 else (-1).coerceIn(evMin, evMax)
                    exposureFloat = defaultEv.toFloat()
                    bound.cameraControl.setExposureCompensationIndex(defaultEv)
                }
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))
    }

    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val rotMatrix = FloatArray(9); val remapped = FloatArray(9); val orient = FloatArray(3)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotMatrix, e.values)
                SensorManager.remapCoordinateSystem(rotMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
                SensorManager.getOrientation(remapped, orient)
                currentRoll = Math.toDegrees(orient[2].toDouble()).toFloat()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (rotSensor != null) sm.registerListener(listener, rotSensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }

    val aspectRatioValue = when (selectedMode) { "SQUARE" -> 1f; "VIDEO" -> 9f / 16f; else -> 3f / 4f }

    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        // 1. iPhone Minimal Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 38.dp, bottom = 10.dp, start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            if (isRecording) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(modifier = Modifier.background(IosRed, RoundedCornerShape(6.dp)).padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(String.format("%02d:%02d", recordSeconds / 60, recordSeconds % 60), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                IosTopIcon(when (flashMode) { ImageCapture.FLASH_MODE_ON -> "⚡"; ImageCapture.FLASH_MODE_OFF -> "⚡✕"; else -> "⚡A" }, flashMode == ImageCapture.FLASH_MODE_ON) {
                    flashMode = when (flashMode) { ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON; ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF; else -> ImageCapture.FLASH_MODE_AUTO }
                    imageCapture.flashMode = flashMode
                }
                IosTopIcon("HDR", smartHdrBurst) { smartHdrBurst = !smartHdrBurst }
                IosTopIcon("☀️ ${exposureFloat.roundToInt()}", exposureFloat != -1f) {
                    val reset = (-1).coerceIn(evMin, evMax)
                    exposureFloat = reset.toFloat()
                    camera?.cameraControl?.setExposureCompensationIndex(reset)
                }
                IosTopIcon(if (poseBitmap == null) "+Pose" else if (poseLocked) "🔒" else "🔓", poseBitmap != null) {
                    if (poseBitmap == null) posePicker.launch("image/*") else poseLocked = !poseLocked
                }
                if (poseBitmap != null) IosTopIcon("✕", false) { poseBitmap = null }
            }
        }

        // 2. Main Viewfinder (Tap = Focus, Long-Press = AE/AF LOCK, Pinch = Smooth Zoom, Drag Up/Down = Brightness)
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(aspectRatioValue).clipToBounds()
                    .pointerInput(poseBitmap, poseLocked, camera) {
                        if (poseBitmap != null && !poseLocked) return@pointerInput
                        detectTapGestures(
                            onTap = { offset ->
                                val pv = previewViewRef ?: return@detectTapGestures; val cam = camera ?: return@detectTapGestures
                                val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                                cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).setAutoCancelDuration(8, TimeUnit.SECONDS).build())
                                focusPoint = offset; isAeAfLocked = false; showZoomDial = false
                            },
                            onLongPress = { offset ->
                                val pv = previewViewRef ?: return@detectTapGestures; val cam = camera ?: return@detectTapGestures
                                val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                                cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).disableAutoCancel().build())
                                focusPoint = offset; isAeAfLocked = true; showZoomDial = false
                                Toast.makeText(context, "AE/AF LOCK", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    .pointerInput(poseBitmap, poseLocked, camera, evMin, evMax, maxHardwareZoom) {
                        if (poseBitmap != null && !poseLocked) return@pointerInput
                        detectTransformGestures { _, pan, zoom, _ ->
                            val cam = camera ?: return@detectTransformGestures
                            if (abs(zoom - 1f) > 0.004f) {
                                // Smooth 2-finger pinch-to-zoom
                                setInstantZoom(animatedZoom.value * zoom)
                            } else if (abs(pan.y) > abs(pan.x) && evMax > evMin) {
                                // Smooth 1-finger vertical brightness drag
                                exposureFloat = (exposureFloat + (-pan.y / 280f) * (evMax - evMin)).coerceIn(evMin.toFloat(), evMax.toFloat())
                                cam.cameraControl.setExposureCompensationIndex(exposureFloat.roundToInt())
                            }
                        }
                    }
            ) {
                // Hardware-Accelerated PERFORMANCE PreviewView for maximum live clarity
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                        }.also { previewViewRef = it }
                    }
                )

                poseBitmap?.let { bmp ->
                    val gMod = if (!poseLocked) Modifier.pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, rot -> poseScale = (poseScale * zoom).coerceIn(0.3f, 4f); poseRotation += rot; poseOffset += pan }
                    } else Modifier
                    Image(bmp.asImageBitmap(), "Pose", contentScale = ContentScale.Fit, alpha = poseAlpha,
                        modifier = Modifier.fillMaxSize().then(gMod).graphicsLayer(scaleX = poseScale, scaleY = poseScale, rotationZ = poseRotation, translationX = poseOffset.x, translationY = poseOffset.y))
                }

                // Grid + Horizon + Yellow Focus Square + Sun Track
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val gridColor = Color.White.copy(alpha = 0.22f)
                    drawLine(gridColor, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), 1f)
                    drawLine(gridColor, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), 1f)
                    drawLine(gridColor, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), 1f)
                    drawLine(gridColor, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), 1f)

                    val levelColor = if (abs(currentRoll) < 2.5f) IosYellow else Color.White.copy(alpha = 0.6f)
                    val cx = size.width / 2; val cy = size.height / 2; val rad = Math.toRadians((-currentRoll).toDouble())
                    drawLine(levelColor, Offset(cx - (45f * cos(rad)).toFloat(), cy - (45f * sin(rad)).toFloat()), Offset(cx + (45f * cos(rad)).toFloat(), cy + (45f * sin(rad)).toFloat()), 2.5f)

                    focusPoint?.let { tap ->
                        val bSize = if (isAeAfLocked) 82f else 72f
                        drawRect(IosYellow, Offset(tap.x - bSize / 2, tap.y - bSize / 2), Size(bSize, bSize), style = Stroke(if (isAeAfLocked) 4f else 2.5f))
                        val trackX = if (tap.x + bSize / 2 + 32f < size.width - 14f) tap.x + bSize / 2 + 24f else tap.x - bSize / 2 - 24f
                        val trackTop = (tap.y - 72f).coerceAtLeast(20f); val trackBottom = (tap.y + 72f).coerceAtMost(size.height - 20f)
                        drawLine(IosYellow.copy(alpha = 0.65f), Offset(trackX, trackTop), Offset(trackX, trackBottom), 2f)
                        val norm = if (evMax > evMin) (exposureFloat - evMin) / (evMax - evMin).toFloat() else 0.5f
                        drawCircle(IosYellow, radius = 9f, center = Offset(trackX, trackBottom - norm * (trackBottom - trackTop)))
                    }
                }

                // Subtle iPhone Shutter Blink
                if (showShutterFlash) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
                }

                if (isAeAfLocked) {
                    Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).background(IosYellow, RoundedCornerShape(4.dp))
                        .clickable { isAeAfLocked = false; focusPoint = null; camera?.cameraControl?.cancelFocusAndMetering() }
                        .padding(horizontal = 10.dp, vertical = 3.dp)) {
                        Text("AE/AF LOCK  ✕", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (selectedMode == "PORTRAIT") {
                    Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).background(IosYellow, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("NATURAL LIGHT", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // iPhone Smooth Zoom Pills + Curved Zoom Dial (drag left/right on pills!)
                if (!useFrontCamera) {
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (showZoomDial) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.86f)
                                    .height(74.dp)
                                    .clip(RoundedCornerShape(topStart = 90.dp, topEnd = 90.dp, bottomStart = 18.dp, bottomEnd = 18.dp))
                                    .background(Color.Black.copy(alpha = 0.58f))
                                    .pointerInput(maxHardwareZoom) {
                                        detectHorizontalDragGestures(
                                            onDragEnd = { scope.launch { delay(1200); showZoomDial = false } }
                                        ) { _, dragAmount ->
                                            val delta = (-dragAmount / 180f) * (maxHardwareZoom - 1f) * 0.55f
                                            setInstantZoom(animatedZoom.value + delta)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val ticks = 28
                                    val centerX = size.width / 2f
                                    for (i in -14..14) {
                                        val x = centerX + i * (size.width / ticks)
                                        val curveY = 26f + (i * i) * 0.16f
                                        val isMajor = i % 5 == 0
                                        drawLine(
                                            color = if (i == 0) IosYellow else Color.White.copy(alpha = if (isMajor) 0.85f else 0.4f),
                                            start = Offset(x, curveY),
                                            end = Offset(x, curveY + if (isMajor) 18f else 10f),
                                            strokeWidth = if (i == 0) 3.5f else 2f
                                        )
                                    }
                                }
                                Text(
                                    text = String.format("%.1fx", animatedZoom.value),
                                    color = IosYellow,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                        }

                        Row(
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
                                .pointerInput(maxHardwareZoom) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { showZoomDial = true },
                                        onDragEnd = { scope.launch { delay(1200); showZoomDial = false } }
                                    ) { _, dragAmount ->
                                        val delta = (-dragAmount / 180f) * (maxHardwareZoom - 1f) * 0.55f
                                        setInstantZoom(animatedZoom.value + delta)
                                    }
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val stops = listOf(1f, 2f, 3f, 5f).filter { it <= maxHardwareZoom + 0.1f }
                            stops.forEach { z ->
                                val sel = abs(animatedZoom.value - z) < 0.25f
                                Box(
                                    modifier = Modifier.size(if (sel) 36.dp else 28.dp).clip(CircleShape)
                                        .background(if (sel) Color.Black.copy(alpha = 0.72f) else Color.Transparent)
                                        .clickable { smoothZoomTo(z) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (sel) String.format("%.1fx", animatedZoom.value).replace(".0x", "x") else "${z.toInt()}",
                                        color = if (sel) IosYellow else Color.White,
                                        fontSize = if (sel) 12.sp else 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (poseBitmap != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pose", color = Color.Gray, fontSize = 11.sp, modifier = Modifier.width(42.dp))
                Slider(value = poseAlpha, onValueChange = { poseAlpha = it }, valueRange = 0.1f..0.9f, modifier = Modifier.weight(1f))
            }
        }

        // 3. iPhone Mode Carousel
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp, horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally)
        ) {
            modes.forEach { mode ->
                val sel = selectedMode == mode
                Text(mode, color = if (sel) IosYellow else Color.White.copy(alpha = 0.65f), fontSize = 13.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, letterSpacing = 0.8.sp,
                    modifier = Modifier.clickable(enabled = !isRecording) { selectedMode = mode })
            }
        }

        // 4. iPhone Bottom Shutter Row (Left: Last Photo Thumbnail | Center: Shutter | Right: Flip Camera)
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 34.dp, top = 4.dp, start = 30.dp, end = 30.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Instant iPhone Gallery Thumbnail
            Box(
                modifier = Modifier.size(50.dp).clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF1C1C1E))
                    .border(1.5f.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .clickable(enabled = lastSavedThumb != null) { lastSavedThumb?.let { onOpenLastPhoto(it) } },
                contentAlignment = Alignment.Center
            ) {
                if (lastSavedThumb != null) {
                    Image(lastSavedThumb!!.asImageBitmap(), "Last Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (isProcessingBg) {
                    CircularProgressIndicator(color = IosYellow, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                }
            }

            // Center: Double-Ring iPhone Shutter (Direct Capture -> Auto Process -> Auto Save!)
            Box(
                modifier = Modifier.size(78.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape).padding(6.dp)
                    .clickable(enabled = !isProcessingBg) {
                        if (selectedMode == "VIDEO") {
                            if (isRecording) { activeRecording?.stop(); activeRecording = null; isRecording = false }
                            else {
                                val cv = ContentValues().apply {
                                    put(MediaStore.Video.Media.DISPLAY_NAME, "Framed_VID_${System.currentTimeMillis()}.mp4")
                                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/FramedCamera")
                                }
                                var pending = videoCapture.output.prepareRecording(context, MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build())
                                if (hasAudioPerm) pending = pending.withAudioEnabled()
                                isRecording = true
                                activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { ev ->
                                    if (ev is VideoRecordEvent.Finalize) { isRecording = false; Toast.makeText(context, if (!ev.hasError()) "Video saved!" else "Video error", Toast.LENGTH_SHORT).show() }
                                }
                            }
                        } else {
                            // Direct iPhone-style capture & automatic background processing
                            val modeNow = selectedMode
                            scope.launch {
                                showShutterFlash = true; delay(90); showShutterFlash = false
                                isProcessingBg = true
                                imageCapture.flashMode = flashMode

                                val useBurst = (smartHdrBurst || modeNow == "NIGHT") && evMax > evMin
                                val rawCaptured = if (useBurst) {
                                    val baseEv = exposureFloat.roundToInt()
                                    val skySafeEv = (baseEv - ((evMax - evMin) / 3).coerceAtLeast(3)).coerceIn(evMin, evMax)
                                    val shadowEv = (baseEv + ((evMax - evMin) / 4).coerceAtLeast(2)).coerceIn(evMin, evMax)
                                    val fNorm = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                    camera?.cameraControl?.setExposureCompensationIndex(skySafeEv); delay(200)
                                    val fDark = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                    camera?.cameraControl?.setExposureCompensationIndex(shadowEv); delay(200)
                                    val fBright = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                    camera?.cameraControl?.setExposureCompensationIndex(baseEv)
                                    withContext(Dispatchers.Default) {
                                        if (fNorm != null && fDark != null && fBright != null) fuseIphoneSmartHdr(fNorm, fDark, fBright)
                                        else fNorm ?: fDark ?: fBright
                                    }
                                } else {
                                    captureSingleFrame(context, imageCapture, aspectRatioValue)
                                }

                                if (rawCaptured != null) {
                                    val finished = withContext(Dispatchers.Default) {
                                        val processed = processAutomaticIphonePipeline(rawCaptured, isNight = modeNow == "NIGHT")
                                        if (modeNow == "PORTRAIT") applyPortraitBokeh(processed) else processed
                                    }
                                    withContext(Dispatchers.IO) { saveBitmapToGallery(context, finished) }
                                    lastSavedThumb = finished
                                }
                                isProcessingBg = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.size(if (isRecording) 30.dp else 62.dp).clip(if (isRecording) RoundedCornerShape(8.dp) else CircleShape).background(if (selectedMode == "VIDEO") IosRed else Color.White))
            }

            // Right: Flip Camera
            Box(
                modifier = Modifier.size(50.dp).clip(CircleShape).background(Color(0xFF1C1C1E))
                    .clickable(enabled = !isRecording) { useFrontCamera = !useFrontCamera },
                contentAlignment = Alignment.Center
            ) { Text("🔄", fontSize = 18.sp) }
        }
    }
}

@Composable
fun FullScreenPhotoViewer(bitmap: Bitmap, onClose: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Captured Photo",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 5f)
                        offset = if (scale > 1f) offset + pan else Offset.Zero
                    }
                }
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
        )
        Box(
            modifier = Modifier.align(Alignment.TopStart).padding(top = 42.dp, start = 16.dp)
                .clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.65f))
                .clickable { onClose() }.padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text("← Camera", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
    }
}

@Composable
fun IosTopIcon(text: String, active: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (active) IosYellow.copy(alpha = 0.22f) else Color(0xFF1C1C1E)).clickable { onClick() }.padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (active) IosYellow else Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

// =========================================================================
// AUTOMATIC ON-DEVICE IPHONE PHOTONIC PIPELINE (NO FILTERS / NO CLOUD API)
// =========================================================================

suspend fun captureSingleFrame(context: Context, imageCapture: ImageCapture, aspectRatio: Float): Bitmap? {
    val file = File(context.cacheDir, "cap_${System.currentTimeMillis()}.jpg")
    val saved = suspendCancellableCoroutine<Boolean> { cont ->
        imageCapture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(o: ImageCapture.OutputFileResults) { if (cont.isActive) cont.resume(true) }
                override fun onError(e: ImageCaptureException) { if (cont.isActive) cont.resume(false) }
            })
    }
    if (!saved) { file.delete(); return null }
    return withContext(Dispatchers.IO) { val raw = decodeOrientedBitmap(file); file.delete(); raw?.let { cropToAspectRatio(it, aspectRatio) } }
}

// Sky-Priority Multi-Frame Smart HDR Fusion
fun fuseIphoneSmartHdr(normal: Bitmap, darkSky: Bitmap, brightShadow: Bitmap): Bitmap {
    val w = normal.width; val h = normal.height
    val dScaled = if (darkSky.width == w && darkSky.height == h) darkSky else Bitmap.createScaledBitmap(darkSky, w, h, true)
    val bScaled = if (brightShadow.width == w && brightShadow.height == h) brightShadow else Bitmap.createScaledBitmap(brightShadow, w, h, true)
    val pN = IntArray(w * h); val pD = IntArray(w * h); val pB = IntArray(w * h); val out = IntArray(w * h)
    normal.getPixels(pN, 0, w, 0, 0, w, h); dScaled.getPixels(pD, 0, w, 0, 0, w, h); bScaled.getPixels(pB, 0, w, 0, 0, w, h)

    val weightLut = FloatArray(256) { v -> val d = (v / 255f) - 0.48f; exp(-(d * d) / 0.075f) + 0.04f }
    for (i in out.indices) {
        val cN = pN[i]; val cD = pD[i]; val cB = pB[i]
        val rN = (cN shr 16) and 0xFF; val gN = (cN shr 8) and 0xFF; val bN = cN and 0xFF
        val rD = (cD shr 16) and 0xFF; val gD = (cD shr 8) and 0xFF; val bD = cD and 0xFF
        val rB = (cB shr 16) and 0xFF; val gB = (cB shr 8) and 0xFF; val bB = cB and 0xFF

        val lumN = (rN + gN + bN) / 3
        // If normal frame is too bright (sky/clouds), heavily favor the darkSky frame!
        val wD = if (lumN > 185) weightLut[(rD + gD + bD) / 3] * 2.8f else weightLut[(rD + gD + bD) / 3]
        val wB = if (lumN < 65) weightLut[(rB + gB + bB) / 3] * 1.9f else weightLut[(rB + gB + bB) / 3] * 0.7f
        val wN = weightLut[lumN] * 1.15f
        val wSum = wN + wD + wB

        out[i] = (0xFF shl 24) or
            (((rN * wN + rD * wD + rB * wB) / wSum).roundToInt().coerceIn(0, 255) shl 16) or
            (((gN * wN + gD * wD + gB * wB) / wSum).roundToInt().coerceIn(0, 255) shl 8) or
            ((bN * wN + bD * wD + bB * wB) / wSum).roundToInt().coerceIn(0, 255)
    }
    if (dScaled != darkSky) dScaled.recycle(); if (bScaled != brightShadow) bScaled.recycle()
    darkSky.recycle(); brightShadow.recycle()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, w, 0, 0, w, h) }
}

// Baked-in Reference-Matched iPhone Engine: Auto Exposure Balance + Anchored Blacks + Sky Roll-Off + Earthy Greens + Deep Clarity
fun processAutomaticIphonePipeline(src: Bitmap, isNight: Boolean): Bitmap {
    val w = src.width; val h = src.height; val pixels = IntArray(w * h); val out = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)

    // Measure scene brightness to adapt shadow lift automatically
    var sumLum = 0L; var sampleCount = 0
    for (i in pixels.indices step 16) {
        val c = pixels[i]
        sumLum += (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
        sampleCount++
    }
    val avgLum = if (sampleCount > 0) (sumLum / sampleCount).toFloat() else 120f
    val shadowLift = if (isNight) 38f else ((130f - avgLum) * 0.45f).coerceIn(14f, 34f)

    // 1. Filmic Tone LUT (Anchored blacks at 0, lifted mid-shadows, strong highlight compression above 0.68)
    val lut = IntArray(256) { i ->
        val x = i / 255f
        val midWeight = 4f * x * (1f - x).pow(2.2f)
        val lifted = (x + (shadowLift / 255f) * midWeight).coerceIn(0f, 1f)
        val skySafe = if (lifted > 0.68f) 0.68f + (lifted - 0.68f) * 0.68f else lifted
        val sCurve = skySafe * skySafe * (3f - 2f * skySafe)
        ((skySafe * 0.72f + sCurve * 0.28f) * 255f).roundToInt().coerceIn(0, 255)
    }

    // 2. Color Science Pass (Reference-matched: Cobalt Sky Recovery + Natural Earthy Greens + Warm Skin Protection)
    for (i in pixels.indices) {
        val c = pixels[i]
        var r = lut[(c shr 16) and 0xFF]
        var g = lut[(c shr 8) and 0xFF]
        var b = lut[c and 0xFF]
        val lum = (r + g + b) / 3

        if (lum > 125 && b >= r + 4 && b >= g - 6) {
            // Sky / Bright Cool Area -> Deepen natural cobalt blue, suppress washed-out white glare
            r = (r * 0.85f).roundToInt().coerceIn(0, 255)
            g = (g * 0.92f).roundToInt().coerceIn(0, 255)
            b = (b * 1.06f).roundToInt().coerceIn(0, 255)
        } else if (g > r + 10 && g > b + 10) {
            // Foliage -> Tame neon Android green into rich earthy green
            g = (g * 0.93f).roundToInt().coerceIn(0, 255)
            r = (r * 1.02f).roundToInt().coerceIn(0, 255)
        } else if (r > g && g > b && lum in 70..205) {
            // Warm midtones / Skin -> Subtle iPhone natural warmth
            r = (r * 1.02f).roundToInt().coerceIn(0, 255)
            g = (g * 1.01f).roundToInt().coerceIn(0, 255)
        }
        pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    System.arraycopy(pixels, 0, out, 0, pixels.size)

    // 3. Edge-Preserving Deep Fusion Clarity (sharpens hair, eyes, architecture; keeps sky/skin noise-free)
    val sharpAmt = if (isNight) 0.42f else 0.62f
    val noiseGate = if (isNight) 10 else 6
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
            val nr = if (abs(dr) > noiseGate) (cr + dr * sharpAmt).roundToInt().coerceIn(0, 255) else cr
            val ng = if (abs(dg) > noiseGate) (cg + dg * sharpAmt).roundToInt().coerceIn(0, 255) else cg
            val nb = if (abs(db) > noiseGate) (cb + db * sharpAmt).roundToInt().coerceIn(0, 255) else cb
            out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, w, 0, 0, w, h) }
}

fun applyPortraitBokeh(src: Bitmap): Bitmap {
    val w = src.width; val h = src.height
    val tiny = Bitmap.createScaledBitmap(src, (w / 14).coerceAtLeast(16), (h / 14).coerceAtLeast(16), true)
    val blurred = Bitmap.createScaledBitmap(tiny, w, h, true); tiny.recycle()
    val sharp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val sc = AndroidCanvas(sharp); sc.drawBitmap(src, 0f, 0f, null)
    sc.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        shader = RadialGradient(w / 2f, h * 0.45f, minOf(w, h) * 0.58f, intArrayOf(AndroidColor.BLACK, AndroidColor.BLACK, AndroidColor.TRANSPARENT), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
    })
    val out = blurred.copy(Bitmap.Config.ARGB_8888, true); AndroidCanvas(out).drawBitmap(sharp, 0f, 0f, null); blurred.recycle(); sharp.recycle(); return out
}

fun decodeOrientedBitmap(file: File): Bitmap? {
    val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
    val rot = when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
    }
    if (rot == 0f) return bmp
    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true); bmp.recycle(); return rotated
}

fun cropToAspectRatio(src: Bitmap, targetRatio: Float): Bitmap {
    val srcRatio = src.width.toFloat() / src.height.toFloat()
    val (cw, ch) = if (srcRatio > targetRatio) (src.height * targetRatio).roundToInt() to src.height else src.width to (src.width / targetRatio).roundToInt()
    val x = ((src.width - cw) / 2).coerceAtLeast(0); val y = ((src.height - ch) / 2).coerceAtLeast(0)
    val c = Bitmap.createBitmap(src, x, y, cw.coerceAtMost(src.width - x), ch.coerceAtMost(src.height - y)); if (c != src) src.recycle(); return c
}

fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Framed_${System.currentTimeMillis()}.jpg"); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FramedCamera"); put(MediaStore.Images.Media.IS_PENDING, 1) }
    }
    val resolver = context.contentResolver; val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return try {
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0); resolver.update(uri, values, null, null) }
        true
    } catch (_: Exception) { false }
}
