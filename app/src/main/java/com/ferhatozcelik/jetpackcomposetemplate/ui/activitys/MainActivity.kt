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
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check if an image was shared from Pinterest or Gallery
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

    if (!hasPermission) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Text("Please allow camera access.", color = Color.White)
        }
    } else if (capturedPhoto == null) {
        CameraScreen(
            initialPoseUri = initialPoseUri,
            onPhotoTaken = { bitmap -> capturedPhoto = bitmap }
        )
    } else {
        EditorScreen(
            originalPhoto = capturedPhoto!!,
            onRetake = { capturedPhoto = null }
        )
    }
}

@Composable
fun CameraScreen(initialPoseUri: Uri?, onPhotoTaken: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // High-Quality ImageCapture (fixes blurry photos)
    val imageCapture = remember {
        val resolutionSelector = ResolutionSelector.Builder()
            .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            .build()
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(resolutionSelector)
            .build()
    }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    // Camera Mode (Auto / HDR / Night), Flash, Zoom, Aspect Ratio
    var cameraMode by remember { mutableStateOf("Auto") }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var aspectRatioLabel by remember { mutableStateOf("3:4") }
    var exposureIndex by remember { mutableFloatStateOf(0f) }
    var tiltAngle by remember { mutableFloatStateOf(0f) }
    var isCapturing by remember { mutableStateOf(false) }

    // Tap-to-Focus indicator
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }

    // Pose Overlay States
    var poseBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var poseAlpha by remember { mutableFloatStateOf(0.4f) }
    var poseScale by remember { mutableFloatStateOf(1f) }
    var poseRotation by remember { mutableFloatStateOf(0f) }
    var poseOffset by remember { mutableStateOf(Offset.Zero) }
    var poseLocked by remember { mutableStateOf(false) }

    // AI "Aimbot" Shot Scanner State
    var aimbotActive by remember { mutableStateOf(false) }
    var aimbotTargetNorm by remember { mutableStateOf<Offset?>(null) } // 0f..1f
    var aimbotHint by remember { mutableStateOf("Tap ✨ to scan scene") }
    var aimbotLocked by remember { mutableStateOf(false) }

    // Load shared Pinterest/Gallery image if present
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
                poseScale = 1f
                poseRotation = 0f
                poseOffset = Offset.Zero
                poseLocked = false
            }
        }
    }

    // Bind / Rebind Camera when Mode (Auto/HDR/Night) changes
    LaunchedEffect(cameraMode, previewViewRef) {
        val pv = previewViewRef ?: return@LaunchedEffect
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = pv.surfaceProvider
            }
            val extensionsFuture = ExtensionsManager.getInstanceAsync(context, cameraProvider)
            extensionsFuture.addListener({
                val extManager = extensionsFuture.get()
                val baseSelector = CameraSelector.DEFAULT_BACK_CAMERA
                val desiredExt = when (cameraMode) {
                    "Night" -> ExtensionMode.NIGHT
                    "HDR" -> ExtensionMode.HDR
                    else -> ExtensionMode.AUTO
                }
                val finalSelector = if (extManager.isExtensionAvailable(baseSelector, desiredExt)) {
                    extManager.getExtensionEnabledCameraSelector(baseSelector, desiredExt)
                } else {
                    if (cameraMode != "Auto") {
                        Toast.makeText(context, "$cameraMode not supported on this lens; using standard", Toast.LENGTH_SHORT).show()
                    }
                    baseSelector
                }
                try {
                    cameraProvider.unbindAll()
                    camera = cameraProvider.bindToLifecycle(lifecycleOwner, finalSelector, preview, imageCapture)
                    camera?.cameraControl?.setZoomRatio(zoomRatio)
                } catch (_: Exception) {}
            }, ContextCompat.getMainExecutor(context))
        }, ContextCompat.getMainExecutor(context))
    }

    // Horizon Level Sensor
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                tiltAngle = Math.toDegrees(atan2(event.values[0].toDouble(), event.values[1].toDouble())).toFloat()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    // Live Aimbot Scanner Loop (updates every 450ms while active)
    LaunchedEffect(aimbotActive) {
        if (!aimbotActive) {
            aimbotTargetNorm = null
            aimbotLocked = false
            aimbotHint = "Tap ✨ to scan scene"
            return@LaunchedEffect
        }
        while (aimbotActive) {
            val frame = previewViewRef?.bitmap
            if (frame != null) {
                val target = withContext(Dispatchers.Default) { findBestFocalPoint(frame) }
                aimbotTargetNorm = target
                val dx = target.x - 0.5f
                val dy = target.y - 0.45f
                val isLevel = abs(tiltAngle) < 3f
                when {
                    abs(dx) < 0.12f && abs(dy) < 0.14f && isLevel -> {
                        aimbotLocked = true
                        aimbotHint = "Perfect frame — tap shutter!"
                    }
                    dx > 0.12f -> { aimbotLocked = false; aimbotHint = "Move your phone right →" }
                    dx < -0.12f -> { aimbotLocked = false; aimbotHint = "← Move your phone left" }
                    dy < -0.14f -> { aimbotLocked = false; aimbotHint = "Tilt phone up ↑" }
                    dy > 0.14f -> { aimbotLocked = false; aimbotHint = "Tilt phone down ↓" }
                    else -> { aimbotLocked = false; aimbotHint = "Straighten horizon level" }
                }
            }
            delay(450)
        }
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
                        val action = FocusMeteringAction.Builder(point).build()
                        cam.cameraControl.startFocusAndMetering(action)
                        focusTapOffset = offset
                        scope.launch {
                            delay(1000)
                            focusTapOffset = null
                        }
                    }
                }
        ) {
            // 1. Live Camera Feed
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).also { previewViewRef = it }
                }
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

            // 3. Grid + Horizon Level + Aimbot Box + Focus Ring
            Canvas(modifier = Modifier.fillMaxSize()) {
                val gridColor = Color.White.copy(alpha = 0.3f)
                drawLine(gridColor, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), 1.5f)
                drawLine(gridColor, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), 1.5f)
                drawLine(gridColor, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), 1.5f)
                drawLine(gridColor, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), 1.5f)

                // Horizon Level
                val isLevel = abs(tiltAngle) < 2.5f
                val levelColor = if (isLevel) Color(0xFF4CAF50) else Color.White.copy(alpha = 0.75f)
                val cx = size.width / 2
                val cy = size.height / 2
                val rad = Math.toRadians((-tiltAngle).toDouble())
                val dx = (55f * cos(rad)).toFloat()
                val dy = (55f * sin(rad)).toFloat()
                drawLine(levelColor, Offset(cx - dx, cy - dy), Offset(cx + dx, cy + dy), 4f)

                // Aimbot Target Box
                aimbotTargetNorm?.let { norm ->
                    val boxW = size.width * 0.44f
                    val boxH = size.height * 0.44f
                    val left = (norm.x * size.width - boxW / 2f).coerceIn(12f, size.width - boxW - 12f)
                    val top = (norm.y * size.height - boxH / 2f).coerceIn(12f, size.height - boxH - 12f)
                    val boxColor = if (aimbotLocked) Color(0xFF4CAF50) else Color(0xFFFFD54F)
                    drawRect(
                        color = boxColor,
                        topLeft = Offset(left, top),
                        size = Size(boxW, boxH),
                        style = Stroke(width = 5f)
                    )
                }

                // Tap-to-Focus Ring
                focusTapOffset?.let { tap ->
                    drawCircle(
                        color = Color(0xFFFFD54F),
                        radius = 45f,
                        center = tap,
                        style = Stroke(width = 3f)
                    )
                }
            }

            if (isCapturing) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Developing Sharp Photo...", color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Top Control Bar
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
            SmallChip(cameraMode, active = cameraMode != "Auto") {
                cameraMode = when (cameraMode) {
                    "Auto" -> "HDR"
                    "HDR" -> "Night"
                    else -> "Auto"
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
            SmallChip("+ Pose") { posePicker.launch("image/*") }
            if (poseBitmap != null) {
                SmallChip(if (poseLocked) "🔒Locked" else "🔓Move", active = poseLocked) {
                    poseLocked = !poseLocked
                }
                SmallChip("✕", active = false) { poseBitmap = null }
            }
        }

        // Bottom Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.65f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Aimbot Status Prompt
            Text(
                text = aimbotHint,
                color = if (aimbotLocked) Color(0xFF4CAF50) else Color(0xFFFFD54F),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )

            Spacer(Modifier.height(6.dp))

            // Zoom Selector (1x, 1.5x, 2x, 3x)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1f, 1.5f, 2f, 3f).forEach { z ->
                    val label = if (z == 1.5f) "1.5x" else "${z.toInt()}x"
                    SmallChip(label, active = zoomRatio == z) {
                        zoomRatio = z
                        camera?.cameraControl?.setZoomRatio(z)
                    }
                }
            }

            // Pose Transparency Slider
            if (poseBitmap != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Pose", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(38.dp))
                    Slider(value = poseAlpha, onValueChange = { poseAlpha = it }, valueRange = 0.1f..0.9f, modifier = Modifier.weight(1f))
                }
            }

            // Exposure Slider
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

            // Shutter Row with Yellow ✨ Aimbot Button
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.size(52.dp))

                // Shutter Button
                Button(
                    enabled = !isCapturing,
                    onClick = {
                        isCapturing = true
                        imageCapture.flashMode = flashMode
                        imageCapture.takePicture(
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    val rotated = image.toBitmap().rotate(image.imageInfo.rotationDegrees)
                                    image.close()
                                    isCapturing = false
                                    onPhotoTaken(rotated)
                                }
                                override fun onError(exception: ImageCaptureException) {
                                    isCapturing = false
                                    Toast.makeText(context, "Capture failed", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    modifier = Modifier.size(72.dp).border(3.dp, Color.Gray, CircleShape)
                ) {}

                // ✨ AI Scene Scanner Toggle
                Button(
                    onClick = { aimbotActive = !aimbotActive },
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (aimbotActive) Color(0xFFFFD54F) else Color(0xFF2B2B2B),
                        contentColor = if (aimbotActive) Color.Black else Color(0xFFFFD54F)
                    ),
                    modifier = Modifier.size(52.dp)
                ) {
                    Text("✨", fontSize = 20.sp)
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
fun EditorScreen(originalPhoto: Bitmap, onRetake: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedLook by remember { mutableStateOf("Clean") }
    var proEnhance by remember { mutableStateOf(true) }
    var addFrame by remember { mutableStateOf(false) }
    var exposureBoost by remember { mutableFloatStateOf(0f) }
    var contrastBoost by remember { mutableFloatStateOf(1.04f) }

    var enhancedPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    // Run real-pixel micro-sharpening in background (no detail alteration)
    LaunchedEffect(originalPhoto, proEnhance) {
        if (proEnhance) {
            isProcessing = true
            enhancedPhoto = withContext(Dispatchers.Default) {
                applyProClarity(originalPhoto)
            }
            isProcessing = false
        } else {
            enhancedPhoto = originalPhoto
        }
    }

    val activeBitmap = enhancedPhoto ?: originalPhoto
    val combinedMatrix = buildCombinedMatrix(selectedLook, exposureBoost, contrastBoost)

    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Photo Preview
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

        // Pro Enhance + Frame Toggles
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            SmallChip(if (proEnhance) "✓ Pro Sharpness" else "Pro Sharpness", active = proEnhance) {
                proEnhance = !proEnhance
            }
            SmallChip(if (addFrame) "✓ White Frame" else "White Frame", active = addFrame) {
                addFrame = !addFrame
            }
        }

        // Brightness & Contrast Sliders
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Light", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(44.dp))
            Slider(value = exposureBoost, onValueChange = { exposureBoost = it }, valueRange = -35f..35f, modifier = Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Punch", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(44.dp))
            Slider(value = contrastBoost, onValueChange = { contrastBoost = it }, valueRange = 0.85f..1.35f, modifier = Modifier.weight(1f))
        }

        // Film Looks Strip (like the video)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Clean", "Golden", "Archive", "Harbor", "Moody", "B&W").forEach { look ->
                SmallChip(look, active = selectedLook == look) { selectedLook = look }
            }
        }

        // Delete & Save Buttons
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 26.dp, start = 20.dp, end = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onRetake) {
                Text("Delete", color = Color.LightGray)
            }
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

// Fast on-device visual saliency scanner for ✨ Aimbot mode
fun findBestFocalPoint(bitmap: Bitmap): Offset {
    val small = Bitmap.createScaledBitmap(bitmap, 48, 64, true)
    val w = small.width
    val h = small.height
    val pixels = IntArray(w * h)
    small.getPixels(pixels, 0, w, 0, 0, w, h)

    var bestScore = -1f
    var bestX = w / 2
    var bestY = h / 2

    val gridCols = 6
    val gridRows = 8
    val cellW = w / gridCols
    val cellH = h / gridRows

    for (gy in 1 until gridRows - 1) {
        for (gx in 1 until gridCols - 1) {
            var score = 0f
            for (y in gy * cellH until (gy + 1) * cellH - 1) {
                for (x in gx * cellW until (gx + 1) * cellW - 1) {
                    val p = pixels[y * w + x]
                    val pr = pixels[y * w + x + 1]
                    val pd = pixels[(y + 1) * w + x]
                    val lum = ((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)
                    val lumR = ((pr shr 16) and 0xFF) + ((pr shr 8) and 0xFF) + (pr and 0xFF)
                    val lumD = ((pd shr 16) and 0xFF) + ((pd shr 8) and 0xFF) + (pd and 0xFF)
                    score += abs(lum - lumR) + abs(lum - lumD)
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestX = gx * cellW + cellW / 2
                bestY = gy * cellH + cellH / 2
            }
        }
    }
    small.recycle()
    return Offset(bestX.toFloat() / w, bestY.toFloat() / h)
}

// Gentle real-pixel sharpening (Unsharp Mask) — enhances crispness without changing details
fun applyProClarity(src: Bitmap): Bitmap {
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    val out = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    System.arraycopy(pixels, 0, out, 0, pixels.size)

    val amount = 0.45f
    for (y in 1 until h - 1) {
        val row = y * w
        for (x in 1 until w - 1) {
            val idx = row + x
            val c = pixels[idx]
            val t = pixels[idx - w]
            val b = pixels[idx + w]
            val l = pixels[idx - 1]
            val r = pixels[idx + 1]

            val cr = (c shr 16) and 0xFF
            val cg = (c shr 8) and 0xFF
            val cb = c and 0xFF

            val avgR = (((t shr 16) and 0xFF) + ((b shr 16) and 0xFF) + ((l shr 16) and 0xFF) + ((r shr 16) and 0xFF)) shr 2
            val avgG = (((t shr 8) and 0xFF) + ((b shr 8) and 0xFF) + ((l shr 8) and 0xFF) + ((r shr 8) and 0xFF)) shr 2
            val avgB = ((t and 0xFF) + (b and 0xFF) + (l and 0xFF) + (r and 0xFF)) shr 2

            val nr = (cr + ((cr - avgR) * amount)).roundToInt().coerceIn(0, 255)
            val ng = (cg + ((cg - avgG) * amount)).roundToInt().coerceIn(0, 255)
            val nb = (cb + ((cb - avgB) * amount)).roundToInt().coerceIn(0, 255)

            out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }
    val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    result.setPixels(out, 0, w, 0, 0, w, h)
    return result
}

fun buildCombinedMatrix(look: String, brightness: Float, contrast: Float): FloatArray {
    val base = when (look) {
        "Golden" -> floatArrayOf(1.14f, 0f, 0f, 0f, 10f, 0f, 1.05f, 0f, 0f, 4f, 0f, 0f, 0.86f, 0f, -10f, 0f, 0f, 0f, 1f, 0f)
        "Archive" -> floatArrayOf(1.06f, 0.05f, 0f, 0f, 8f, 0f, 1.02f, 0.02f, 0f, 6f, 0f, 0.04f, 0.90f, 0f, 12f, 0f, 0f, 0f, 1f, 0f)
        "Harbor" -> floatArrayOf(0.94f, 0f, 0f, 0f, -4f, 0f, 1.02f, 0f, 0f, 2f, 0f, 0f, 1.12f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)
        "Moody" -> floatArrayOf(0.90f, 0f, 0f, 0f, -10f, 0f, 0.95f, 0f, 0f, -6f, 0f, 0f, 1.06f, 0f, 4f, 0f, 0f, 0f, 1f, 0f)
        "B&W" -> floatArrayOf(0.33f, 0.59f, 0.11f, 0f, 0f, 0.33f, 0.59f, 0.11f, 0f, 0f, 0.33f, 0.59f, 0.11f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        else -> floatArrayOf(1.03f, 0f, 0f, 0f, 0f, 0f, 1.03f, 0f, 0f, 0f, 0f, 0f, 1.03f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
    }
    val offset = (-128f * contrast + 128f) + brightness
    val m = AndroidColorMatrix(base)
    val adjust = AndroidColorMatrix(
        floatArrayOf(
            contrast, 0f, 0f, 0f, offset,
            0f, contrast, 0f, 0f, offset,
            0f, 0f, contrast, 0f, offset,
            0f, 0f, 0f, 1f, 0f
        )
    )
    m.postConcat(adjust)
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

fun Bitmap.rotate(degrees: Int): Bitmap {
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}

