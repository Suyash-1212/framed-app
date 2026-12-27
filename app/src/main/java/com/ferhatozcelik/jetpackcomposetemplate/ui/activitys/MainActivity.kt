package com.ferhatozcelik.jetpackcomposetemplate.ui.activitys
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.hardware.camera2.CaptureRequest
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop

private const val IPHONE_STYLE_AGSL = """
    uniform shader composable;
    uniform float contrast;
    uniform float saturation;
    uniform float warmth;
    uniform float skyGuard;

    half4 main(float2 fragCoord) {
        half4 c = composable.eval(fragCoord);
        half3 rgb = c.rgb;

        // Anchored blacks + smooth highlight roll-off
        rgb = clamp(rgb, 0.0, 1.0);
        half lum = dot(rgb, half3(0.299, 0.587, 0.114));
        half roll = mix(1.0, 0.78, smoothstep(0.65, 1.0, lum) * skyGuard);
        rgb *= roll;

        // Cobalt sky protection without crushing shadows
        half isSky = smoothstep(0.55, 0.92, lum) * step(rgb.r - 0.03, rgb.b);
        rgb.r = mix(rgb.r, rgb.r * 0.90, isSky * skyGuard);
        rgb.b = mix(rgb.b, min(1.0, rgb.b * 1.05), isSky * skyGuard);

        // Saturation & warmth
        half3 gray = half3(lum);
        rgb = mix(gray, rgb, saturation);
        rgb = (rgb - 0.5) * contrast + 0.5;
        rgb.r = clamp(rgb.r + warmth * 0.04, 0.0, 1.0);
        rgb.b = clamp(rgb.b - warmth * 0.04, 0.0, 1.0);

        return half4(clamp(rgb, 0.0, 1.0), c.a);
    }
"""

@OptIn(ExperimentalCamera2Interop::class)
fun ImageCapture.Builder.applyCleanIspInterop(): ImageCapture.Builder {
    Camera2Interop.Extender(this)
        .setCaptureRequestOption(
            CaptureRequest.NOISE_REDUCTION_MODE,
            CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
        )
        .setCaptureRequestOption(
            CaptureRequest.EDGE_MODE,
            CaptureRequest.EDGE_MODE_OFF
        )
    return this
}

fun buildIphonePreviewRenderEffect(style: String): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    val (contrast, saturation, warmth, skyGuard) = when (style) {
        "RICH" -> listOf(1.12f, 1.04f, -0.1f, 0.9f)
        "VIBRANT" -> listOf(1.05f, 1.22f, 0.1f, 1.0f)
        "WARM" -> listOf(1.04f, 1.08f, 0.65f, 0.85f)
        else -> listOf(1.04f, 1.05f, 0.15f, 0.85f) // STANDARD
    }
    val shader = RuntimeShader(IPHONE_STYLE_AGSL).apply {
        setFloatUniform("contrast", contrast)
        setFloatUniform("saturation", saturation)
        setFloatUniform("warmth", warmth)
        setFloatUniform("skyGuard", skyGuard)
    }
    return RenderEffect.createRuntimeShaderEffect(shader, "composable")
}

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
import androidx.compose.animation.core.CubicBezierEasing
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
import androidx.compose.ui.geometry.CornerRadius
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
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.*
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.*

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
    var photoStyle by remember { mutableStateOf("STANDARD") }
    var apertureF by remember { mutableFloatStateOf(2.8f) }

    val imageCapture = remember {
        val binned12Mp = ResolutionStrategy(
            android.util.Size(4000, 3000),
            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
        )
        ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        .setJpegQuality(96)
        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(binned12Mp).build())
        .applyCleanIspInterop()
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
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }

    val animatedZoom = remember { Animatable(1f) }
    var maxHardwareZoom by remember { mutableFloatStateOf(5f) }
    var showZoomDial by remember { mutableStateOf(false) }
    var zoomAnimJob by remember { mutableStateOf<Job?>(null) }

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusNorm by remember { mutableStateOf(Offset(0.5f, 0.42f)) }
    var isAeAfLocked by remember { mutableStateOf(false) }
    var evMin by remember { mutableIntStateOf(-12) }
    var evMax by remember { mutableIntStateOf(12) }
    var exposureFloat by remember { mutableFloatStateOf(0f) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var isProcessingBg by remember { mutableStateOf(false) }
    var lastSavedThumb by remember { mutableStateOf<Bitmap?>(null) }

    var currentYaw by remember { mutableFloatStateOf(0f) }
    var currentPitch by remember { mutableFloatStateOf(0f) }
    var currentRoll by remember { mutableFloatStateOf(0f) }

    var poseBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var poseAlpha by remember { mutableFloatStateOf(0.4f) }
    var poseScale by remember { mutableFloatStateOf(1f) }
    var poseRotation by remember { mutableFloatStateOf(0f) }
    var poseOffset by remember { mutableStateOf(Offset.Zero) }
    var poseLocked by remember { mutableStateOf(false) }

    var aimbotPhase by remember { mutableStateOf("IDLE") }
    var countdownNumber by remember { mutableIntStateOf(3) }
    var aimbotResult by remember { mutableStateOf<AimbotResult?>(null) }
    var anchorYaw by remember { mutableFloatStateOf(0f) }
    var anchorPitch by remember { mutableFloatStateOf(0f) }

    val zoomCurve = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }

    fun smoothZoomTo(target: Float) {
        val clamped = target.coerceIn(1f, maxHardwareZoom)
        zoomAnimJob?.cancel()
        zoomAnimJob = scope.launch {
            animatedZoom.animateTo(clamped, tween(durationMillis = 420, easing = zoomCurve)) {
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

    LaunchedEffect(previewViewRef, useFrontCamera, selectedMode == "VIDEO") {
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
                isAeAfLocked = false; focusPoint = null; aimbotPhase = "IDLE"
                val expState = bound.cameraInfo.exposureState
                if (expState.isExposureCompensationSupported) {
                    evMin = expState.exposureCompensationRange.lower
                    evMax = expState.exposureCompensationRange.upper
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
                currentYaw = Math.toDegrees(orient[0].toDouble()).toFloat()
                currentPitch = Math.toDegrees(orient[1].toDouble()).toFloat()
                currentRoll = Math.toDegrees(orient[2].toDouble()).toFloat()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (rotSensor != null) sm.registerListener(listener, rotSensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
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
                smoothZoomTo(aimbotResult!!.recommendedZoom)
            }
        }
    }

    val aspectRatioValue = when (selectedMode) { "SQUARE" -> 1f; "VIDEO" -> 9f / 16f; else -> 3f / 4f }

    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        // 1. Top Control Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 38.dp, bottom = 10.dp, start = 14.dp, end = 14.dp),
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
                IosTopIcon("☀️ ${exposureFloat.roundToInt()}", exposureFloat != 0f) {
                    val reset = (-1).coerceIn(evMin, evMax)
                    exposureFloat = reset.toFloat()
                    camera?.cameraControl?.setExposureCompensationIndex(reset)
                }
                if (selectedMode != "VIDEO") {
                    IosTopIcon(when (aimbotPhase) { "IDLE" -> "✨ Aim"; "LOCKED" -> "↻ Aim"; else -> "✕ Aim" }, aimbotPhase != "IDLE") {
                        if (aimbotPhase != "IDLE") {
                            aimbotPhase = "IDLE"; aimbotResult = null; smoothZoomTo(1f)
                        } else {
                            scope.launch {
                                aimbotPhase = "COUNTDOWN"
                                val scanJob = launch {
                                    val snap = previewViewRef?.bitmap
                                    aimbotResult = snap?.let { withContext(Dispatchers.Default) { detectAimbotSubject(it) } }
                                }
                                for (i in 3 downTo 1) { countdownNumber = i; delay(500); if (aimbotPhase != "COUNTDOWN") return@launch }
                                scanJob.join()
                                if (aimbotPhase == "COUNTDOWN" && aimbotResult != null) {
                                    anchorYaw = currentYaw; anchorPitch = currentPitch; aimbotPhase = "GUIDING"
                                } else aimbotPhase = "IDLE"
                            }
                        }
                    }
                }
                IosTopIcon(if (poseBitmap == null) "+Pose" else if (poseLocked) "🔒" else "🔓", poseBitmap != null) {
                    if (poseBitmap == null) posePicker.launch("image/*") else poseLocked = !poseLocked
                }
                if (poseBitmap != null) IosTopIcon("✕", false) { poseBitmap = null }
            }
        }

        // 2. Viewfinder Area (clamped inside weight(1f) so 9:16 Video never collides with controls below)
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier.fillMaxSize().clipToBounds()
                    .pointerInput(poseBitmap, poseLocked, camera) {
                        if (poseBitmap != null && !poseLocked) return@pointerInput
                        detectTapGestures(
                            onTap = { offset ->
                                val pv = previewViewRef ?: return@detectTapGestures; val cam = camera ?: return@detectTapGestures
                                val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                                cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).setAutoCancelDuration(8, TimeUnit.SECONDS).build())
                                focusPoint = offset
                                focusNorm = Offset((offset.x / pv.width.coerceAtLeast(1)).coerceIn(0.15f, 0.85f), (offset.y / pv.height.coerceAtLeast(1)).coerceIn(0.15f, 0.85f))
                                isAeAfLocked = false; showZoomDial = false
                            },
                            onLongPress = { offset ->
                                val pv = previewViewRef ?: return@detectTapGestures; val cam = camera ?: return@detectTapGestures
                                val pt = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                                cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).disableAutoCancel().build())
                                focusPoint = offset
                                focusNorm = Offset((offset.x / pv.width.coerceAtLeast(1)).coerceIn(0.15f, 0.85f), (offset.y / pv.height.coerceAtLeast(1)).coerceIn(0.15f, 0.85f))
                                isAeAfLocked = true; showZoomDial = false
                                Toast.makeText(context, "AE/AF LOCK", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    .pointerInput(poseBitmap, poseLocked, camera, evMin, evMax, maxHardwareZoom) {
                        if (poseBitmap != null && !poseLocked) return@pointerInput
                        detectTransformGestures { _, pan, zoom, _ ->
                            val cam = camera ?: return@detectTransformGestures
                            if (abs(zoom - 1f) > 0.004f) setInstantZoom(animatedZoom.value * zoom)
                            else if (abs(pan.y) > abs(pan.x) && evMax > evMin) {
                                exposureFloat = (exposureFloat + (-pan.y / 280f) * (evMax - evMin)).coerceIn(evMin.toFloat(), evMax.toFloat())
                                cam.cameraControl.setExposureCompensationIndex(exposureFloat.roundToInt())
                            }
                        }
                    }
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                        }.also { previewViewRef = it }
                    },
                    update = { previewView ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && selectedMode != "VIDEO") {
            previewView.setRenderEffect(buildIphonePreviewRenderEffect(photoStyle))
        } else {
            previewView.setRenderEffect(null)
        }
    },
                )

                poseBitmap?.let { bmp ->
                    val gMod = if (!poseLocked) Modifier.pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, rot -> poseScale = (poseScale * zoom).coerceIn(0.3f, 4f); poseRotation += rot; poseOffset += pan }
                    } else Modifier
                    Image(bmp.asImageBitmap(), "Pose", contentScale = ContentScale.Fit, alpha = poseAlpha,
                        modifier = Modifier.fillMaxSize().then(gMod).graphicsLayer(scaleX = poseScale, scaleY = poseScale, rotationZ = poseRotation, translationX = poseOffset.x, translationY = poseOffset.y))
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val gridColor = Color.White.copy(alpha = 0.22f)
                    drawLine(gridColor, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), 1f)
                    drawLine(gridColor, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), 1f)
                    drawLine(gridColor, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), 1f)
                    drawLine(gridColor, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), 1f)

                    val levelColor = if (abs(currentRoll) < 2.5f) IosYellow else Color.White.copy(alpha = 0.6f)
                    val cx = size.width / 2; val cy = size.height / 2; val rad = Math.toRadians((-currentRoll).toDouble())
                    drawLine(levelColor, Offset(cx - (45f * cos(rad)).toFloat(), cy - (45f * sin(rad)).toFloat()), Offset(cx + (45f * cos(rad)).toFloat(), cy + (45f * sin(rad)).toFloat()), 2.5f)

                    if (aimbotPhase == "GUIDING" && liveBoxCenter != null && aimbotResult != null) {
                        val bw = (aimbotResult!!.boxW * size.width).coerceIn(size.width * 0.28f, size.width * 0.65f)
                        val bh = (aimbotResult!!.boxH * size.height).coerceIn(size.height * 0.28f, size.height * 0.65f)
                        val left = (liveBoxCenter.x * size.width - bw / 2f).coerceIn(8f, size.width - bw - 8f)
                        val top = (liveBoxCenter.y * size.height - bh / 2f).coerceIn(8f, size.height - bh - 8f)
                        drawRoundRect(IosYellow, Offset(left, top), Size(bw, bh), CornerRadius(22f, 22f), style = Stroke(5f))
                    }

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

                if (showShutterFlash) Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))

                if (isAeAfLocked) {
                    Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).background(IosYellow, RoundedCornerShape(4.dp))
                        .clickable { isAeAfLocked = false; focusPoint = null; camera?.cameraControl?.cancelFocusAndMetering() }
                        .padding(horizontal = 10.dp, vertical = 3.dp)) {
                        Text("AE/AF LOCK  ✕", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (selectedMode == "PORTRAIT") {
                    Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).background(IosYellow, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("PORTRAIT SEGMENTATION", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                if (aimbotPhase == "COUNTDOWN") {
                    Text(countdownNumber.toString(), color = Color.White, fontSize = 54.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
                }

                if (aimbotPhase != "IDLE") {
                    val msg = when (aimbotPhase) {
                        "COUNTDOWN" -> "Finding your shot..."
                        "LOCKED" -> "● ${aimbotResult?.label ?: "Locked"} — ${aimbotResult?.tip ?: ""}"
                        else -> liveBoxCenter?.let { c ->
                            when { c.x - 0.5f > 0.085f -> "Move right →"; c.x - 0.5f < -0.085f -> "← Move left"; c.y - 0.5f < -0.095f -> "Tilt up ↑"; c.y - 0.5f > 0.095f -> "Tilt down ↓"; else -> "Hold steady..." }
                        } ?: "Framing..."
                    }
                    Box(modifier = Modifier.align(Alignment.TopCenter).padding(top = 42.dp).background(Color.Black.copy(alpha = 0.68f), RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 5.dp)) {
                        Text(msg, color = if (aimbotPhase == "LOCKED") Color(0xFF34C759) else IosYellow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 3. Dedicated Zoom Slot (outside viewfinder so Video mode never overlaps Mode Carousel)
        if (!useFrontCamera) {
            Column(
                modifier = Modifier.fillMaxWidth().background(Color.Black).padding(top = 6.dp, bottom = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (showZoomDial) {
                    Box(
                        modifier = Modifier.fillMaxWidth(0.84f).height(58.dp)
                            .clip(RoundedCornerShape(topStart = 80.dp, topEnd = 80.dp, bottomStart = 18.dp, bottomEnd = 18.dp))
                            .background(Color(0xFF1C1C1E))
                            .pointerInput(maxHardwareZoom) {
                                detectHorizontalDragGestures(onDragEnd = { scope.launch { delay(1200); showZoomDial = false } }) { _, drag ->
                                    setInstantZoom(animatedZoom.value + (-drag / 180f) * (maxHardwareZoom - 1f) * 0.55f)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val centerX = size.width / 2f
                            for (i in -14..14) {
                                val x = centerX + i * (size.width / 28f)
                                val curveY = 22f + (i * i) * 0.12f
                                drawLine(if (i == 0) IosYellow else Color.White.copy(alpha = if (i % 5 == 0) 0.85f else 0.4f), Offset(x, curveY), Offset(x, curveY + if (i % 5 == 0) 14f else 8f), if (i == 0) 3.5f else 2f)
                            }
                        }
                        Text(String.format("%.1fx", animatedZoom.value), color = IosYellow, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopCenter).padding(top = 3.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                }
                Row(
                    modifier = Modifier.background(Color(0xFF1C1C1E), RoundedCornerShape(22.dp))
                        .pointerInput(maxHardwareZoom) {
                            detectHorizontalDragGestures(onDragStart = { showZoomDial = true }, onDragEnd = { scope.launch { delay(1200); showZoomDial = false } }) { _, drag ->
                                setInstantZoom(animatedZoom.value + (-drag / 180f) * (maxHardwareZoom - 1f) * 0.55f)
                            }
                        }.padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(1f, 2f, 3f, 5f).filter { it <= maxHardwareZoom + 0.1f }.forEach { z ->
                        val sel = abs(animatedZoom.value - z) < 0.25f
                        Box(modifier = Modifier.size(if (sel) 34.dp else 26.dp).clip(CircleShape).background(if (sel) Color.Black.copy(alpha = 0.72f) else Color.Transparent).clickable { smoothZoomTo(z) }, contentAlignment = Alignment.Center) {
                            Text(if (sel) String.format("%.1fx", animatedZoom.value).replace(".0x", "x") else "${z.toInt()}", color = if (sel) IosYellow else Color.White, fontSize = if (sel) 11.sp else 10.sp, fontWeight = FontWeight.Bold)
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

        // 4. Mode Carousel
        Box(modifier = Modifier.fillMaxWidth().background(Color.Black).padding(vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally)
            ) {
                modes.forEach { mode ->
                    val sel = selectedMode == mode
                    Text(mode, color = if (sel) IosYellow else Color.White.copy(alpha = 0.65f), fontSize = 13.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, letterSpacing = 0.8.sp,
                        modifier = Modifier.clickable(enabled = !isRecording) { selectedMode = mode })
                }
            }
        }

        // 5. Bottom Shutter Row
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 34.dp, top = 4.dp, start = 30.dp, end = 30.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(50.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1C1C1E))
                    .border(1.5f.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .clickable(enabled = lastSavedThumb != null) { lastSavedThumb?.let { onOpenLastPhoto(it) } },
                contentAlignment = Alignment.Center
            ) {
                if (lastSavedThumb != null) Image(lastSavedThumb!!.asImageBitmap(), "Last Photo", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (isProcessingBg) CircularProgressIndicator(color = IosYellow, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            }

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
                            val modeNow = selectedMode
                            val focusTarget = focusNorm
                            scope.launch {
                                showShutterFlash = true; delay(80); showShutterFlash = false
                                isProcessingBg = true
                                imageCapture.flashMode = flashMode
                                val raw = captureSingleFrame(context, imageCapture, aspectRatioValue)
                                if (raw != null) {
                                    val finished = withContext(Dispatchers.Default) {
                                        val clean = processFastIphonePipeline(raw, isNight = modeNow == "NIGHT")
                                        if (modeNow == "PORTRAIT") applyMlKitPortraitBokeh(clean, focusTarget) else clean
                                    }
                                    withContext(Dispatchers.IO) { saveBitmapToGallery(context, finished) }
                                    lastSavedThumb = finished
                                } else {
                                    Toast.makeText(context, "Capture failed", Toast.LENGTH_SHORT).show()
                                }
                                isProcessingBg = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.size(if (isRecording) 30.dp else 62.dp).clip(if (isRecording) RoundedCornerShape(8.dp) else CircleShape).background(if (selectedMode == "VIDEO") IosRed else Color.White))
            }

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
            bitmap = bitmap.asImageBitmap(), contentDescription = "Captured Photo", contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
            }.graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
        )
        Box(modifier = Modifier.align(Alignment.TopStart).padding(top = 42.dp, start = 16.dp)
            .clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.65f))
            .clickable { onClose() }.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text("← Camera", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
    }
}

@Composable
fun IosTopIcon(text: String, active: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (active) IosYellow.copy(alpha = 0.22f) else Color(0xFF1C1C1E)).clickable { onClick() }.padding(horizontal = 9.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (active) IosYellow else Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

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

fun processFastIphonePipeline(src: Bitmap, isNight: Boolean): Bitmap {
    val w = src.width; val h = src.height
    val pixels = IntArray(w * h); val out = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)

    val shadowLift = if (isNight) 22f else 10f
    val lut = IntArray(256) { i ->
        val x = i / 255f
        val lifted = (x + (shadowLift / 255f) * (4f * x * (1f - x).pow(2.4f))).coerceIn(0f, 1f)
        val skySafe = when {
            lifted > 0.82f -> 0.76f + (lifted - 0.82f) * 0.25f
            lifted > 0.62f -> 0.62f + (lifted - 0.62f) * 0.70f
            else -> lifted
        }
        val sCurve = skySafe * skySafe * (3f - 2f * skySafe)
        ((skySafe * 0.78f + sCurve * 0.22f) * 255f).roundToInt().coerceIn(0, 255)
    }

    for (i in pixels.indices) {
        val c = pixels[i]
        var r = lut[(c shr 16) and 0xFF]
        var g = lut[(c shr 8) and 0xFF]
        var b = lut[c and 0xFF]
        val lum = (r + g + b) / 3
        if (lum > 135 && b >= r + 5 && b >= g - 4) {
            r = (r * 0.90f).roundToInt().coerceIn(0, 255)
            g = (g * 0.95f).roundToInt().coerceIn(0, 255)
            b = (b * 1.04f).roundToInt().coerceIn(0, 255)
        }
        pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    System.arraycopy(pixels, 0, out, 0, pixels.size)

    val sharpAmt = if (isNight) 0.25f else 0.42f
    val noiseGate = if (isNight) 14 else 9
    for (y in 1 until h - 1) {
        val row = y * w
        for (x in 1 until w - 1) {
            val idx = row + x
            val c = pixels[idx]
            val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
            if ((cr + cg + cb) / 3 > 225) {
                out[idx] = c
                continue
            }
            val t = pixels[idx - w]; val b = pixels[idx + w]; val l = pixels[idx - 1]; val r = pixels[idx + 1]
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

suspend fun applyMlKitPortraitBokeh(src: Bitmap, focusNorm: Offset): Bitmap {
    val maskBitmap = runSubjectMask(src)
    val w = src.width; val h = src.height
    val pass1 = Bitmap.createScaledBitmap(src, (w / 6).coerceAtLeast(32), (h / 6).coerceAtLeast(32), true)
    val blurred = Bitmap.createScaledBitmap(pass1, w, h, true)
    pass1.recycle()

    val fgMask = if (maskBitmap != null) {
        val scaledMask = Bitmap.createScaledBitmap(maskBitmap, w, h, true)
        if (scaledMask != maskBitmap) maskBitmap.recycle()
        scaledMask
    } else {
        createRadialFallbackMask(w, h, focusNorm)
    }

    val sharpMasked = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val sc = AndroidCanvas(sharpMasked)
    sc.drawBitmap(src, 0f, 0f, null)
    sc.drawBitmap(fgMask, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    })

    val out = blurred.copy(Bitmap.Config.ARGB_8888, true)
    AndroidCanvas(out).drawBitmap(sharpMasked, 0f, 0f, null)
    blurred.recycle(); fgMask.recycle(); sharpMasked.recycle()
    return out
}

suspend fun runSubjectMask(src: Bitmap): Bitmap? = suspendCancellableCoroutine { cont ->
    val options = SubjectSegmenterOptions.Builder()
        .enableForegroundConfidenceMask()
        .build()
    val segmenter = SubjectSegmentation.getClient(options)
    val image = com.google.mlkit.vision.common.InputImage.fromBitmap(src, 0)

    segmenter.process(image)
        .addOnSuccessListener { result ->
            val buffer: FloatBuffer? = result.foregroundConfidenceMask
            val mw = src.width
            val mh = src.height
            val expectedCount = mw * mh
            if (buffer == null || mw <= 0 || mh <= 0 || buffer.remaining() < expectedCount) {
                segmenter.close()
                if (cont.isActive) cont.resume(null)
                return@addOnSuccessListener
            }
            val mask = Bitmap.createBitmap(mw, mh, Bitmap.Config.ALPHA_8)
            val pixels = ByteArray(expectedCount)
            buffer.rewind()
            for (i in 0 until expectedCount) {
                val conf = buffer.get().coerceIn(0f, 1f)
                pixels[i] = (conf * 255f).roundToInt().toByte()
            }
            mask.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(pixels))
            segmenter.close()
            if (cont.isActive) cont.resume(mask)
        }
        .addOnFailureListener {
            segmenter.close()
            if (cont.isActive) cont.resume(null)
        }
}
fun createRadialFallbackMask(w: Int, h: Int, focusNorm: Offset): Bitmap {
    val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val cx = focusNorm.x * w
    val cy = focusNorm.y * h
    val outerRadius = minOf(w, h) * 0.68f
    val innerStop = (minOf(w, h) * 0.22f / outerRadius).coerceIn(0.05f, 0.5f)
    AndroidCanvas(mask).drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx, cy, outerRadius,
            intArrayOf(AndroidColor.WHITE, AndroidColor.argb(180, 255, 255, 255), AndroidColor.TRANSPARENT),
            floatArrayOf(innerStop, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
    })
    return mask
}

fun detectAimbotSubject(bitmap: Bitmap): AimbotResult {
    val small = Bitmap.createScaledBitmap(bitmap, 48, 64, true)
    val w = small.width; val h = small.height; val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
    var best = -1f; var bx = w / 2; var by = h / 2
    for (gy in 1..6) for (gx in 1..4) {
        var s = 0f
        for (y in gy * 8 until (gy + 1) * 8 - 1) for (x in gx * 8 until (gx + 1) * 8 - 1) {
            val p = px[y * w + x]; val pr = px[y * w + x + 1]; val pd = px[(y + 1) * w + x]
            val l = ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
            s += abs(l - (((pr shr 16) and 0xFF) + ((pr shr 8) and 0xFF) + (pr and 0xFF))) + abs(l - (((pd shr 16) and 0xFF) + ((pd shr 8) and 0xFF) + (pd and 0xFF)))
        }
        if (s > best) { best = s; bx = gx * 8 + 4; by = gy * 8 + 4 }
    }
    small.recycle()
    return AimbotResult((bx.toFloat() / w).coerceIn(0.2f, 0.8f), (by.toFloat() / h).coerceIn(0.2f, 0.8f), 0.44f, 0.44f, "key subject", "steady shot, tap shutter", 1.5f)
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
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0); resolver.update(uri, values, null, null) }
        true
    } catch (_: Exception) { false }
}

fun normalizeAngleDelta(delta: Float): Float {
    var d = delta; while (d > 180f) d -= 360f; while (d < -180f) d += 360f; return d
}
