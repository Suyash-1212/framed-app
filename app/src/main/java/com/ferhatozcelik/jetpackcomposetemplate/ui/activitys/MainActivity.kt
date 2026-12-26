package com.ferhatozcelik.jetpackcomposetemplate.ui.activitys
import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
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
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlin.math.atan2

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                FramedPoseCameraApp()
            }
        }
    }
}

@Composable
fun FramedPoseCameraApp() {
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
        CameraScreen(onPhotoTaken = { bitmap -> capturedPhoto = bitmap })
    } else {
        EditorScreen(
            photo = capturedPhoto!!,
            onRetake = { capturedPhoto = null }
        )
    }
}

@Composable
fun CameraScreen(onPhotoTaken: (Bitmap) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val imageCapture = remember { ImageCapture.Builder().build() }
    var camera by remember { mutableStateOf<Camera?>(null) }

    // Pose Overlay States
    var poseBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var poseAlpha by remember { mutableFloatStateOf(0.4f) }
    var poseScale by remember { mutableFloatStateOf(1f) }
    var poseRotation by remember { mutableFloatStateOf(0f) }
    var poseOffset by remember { mutableStateOf(Offset.Zero) }

    // Pro Controls States
    var aspectRatioLabel by remember { mutableStateOf("9:16") }
    var exposureIndex by remember { mutableFloatStateOf(0f) }
    var tiltAngle by remember { mutableFloatStateOf(0f) }

    // Gallery Picker for Pose Reference Photo
    val posePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            context.contentResolver.openInputStream(it)?.use { stream ->
                poseBitmap = BitmapFactory.decodeStream(stream)
                poseScale = 1f
                poseRotation = 0f
                poseOffset = Offset.Zero
            }
        }
    }

    // Horizon Level Sensor
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val x = event.values[0]
                val y = event.values[1]
                tiltAngle = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(listener) }
    }

    val aspectRatioValue = when (aspectRatioLabel) {
        "1:1" -> 1f
        "3:4" -> 3f / 4f
        else -> 9f / 16f
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {

        // Camera + Overlay Frame
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(aspectRatioValue)
                .clipToBounds()
        ) {
            // 1. Live Camera Feed
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx)
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        val cameraProvider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        cameraProvider.unbindAll()
                        camera = cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            imageCapture
                        )
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )

            // 2. Interactive Ghost Pose Overlay (Pinch, Drag, Rotate)
            poseBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Pose Overlay",
                    contentScale = ContentScale.Fit,
                    alpha = poseAlpha,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, rotation ->
                                poseScale = (poseScale * zoom).coerceIn(0.3f, 4f)
                                poseRotation += rotation
                                poseOffset += pan
                            }
                        }
                        .graphicsLayer(
                            scaleX = poseScale,
                            scaleY = poseScale,
                            rotationZ = poseRotation,
                            translationX = poseOffset.x,
                            translationY = poseOffset.y
                        )
                )
            }

            // 3. Rule of Thirds Grid + Horizon Level
            Canvas(modifier = Modifier.fillMaxSize()) {
                val gridColor = Color.White.copy(alpha = 0.35f)
                drawLine(gridColor, Offset(size.width / 3, 0f), Offset(size.width / 3, size.height), 2f)
                drawLine(gridColor, Offset(size.width * 2 / 3, 0f), Offset(size.width * 2 / 3, size.height), 2f)
                drawLine(gridColor, Offset(0f, size.height / 3), Offset(size.width, size.height / 3), 2f)
                drawLine(gridColor, Offset(0f, size.height * 2 / 3), Offset(size.width, size.height * 2 / 3), 2f)

                // Horizon Level Line (Green when straight)
                val isLevel = abs(tiltAngle) < 2.5f
                val levelColor = if (isLevel) Color.Green else Color.White.copy(alpha = 0.8f)
                val centerX = size.width / 2
                val centerY = size.height / 2
                val halfLen = 60f
                val rad = Math.toRadians((-tiltAngle).toDouble())
                val dx = (halfLen * kotlin.math.cos(rad)).toFloat()
                val dy = (halfLen * kotlin.math.sin(rad)).toFloat()
                drawLine(levelColor, Offset(centerX - dx, centerY - dy), Offset(centerX + dx, centerY + dy), 5f)
            }
        }

        // Top Bar: Aspect Ratio + Load/Clear Pose
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 40.dp, start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Button(
                onClick = {
                    aspectRatioLabel = when (aspectRatioLabel) {
                        "9:16" -> "3:4"
                        "3:4" -> "1:1"
                        else -> "9:16"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray.copy(alpha = 0.7f))
            ) {
                Text(aspectRatioLabel, color = Color.White)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { posePicker.launch("image/*") },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray.copy(alpha = 0.7f))
                ) {
                    Text("+ Pose", color = Color.White)
                }
                if (poseBitmap != null) {
                    Button(
                        onClick = { poseBitmap = null },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(alpha = 0.7f))
                    ) {
                        Text("X", color = Color.White)
                    }
                }
            }
        }

        // Bottom Controls: Sliders + Shutter
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Pose Transparency Slider (only shows when a pose is loaded)
            if (poseBitmap != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Pose", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                    Slider(
                        value = poseAlpha,
                        onValueChange = { poseAlpha = it },
                        valueRange = 0.1f..0.9f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Exposure (EV) Slider
            val evRange = camera?.cameraInfo?.exposureState?.exposureCompensationRange
            if (evRange != null && evRange.lower < evRange.upper) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("EV", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(44.dp))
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

            Spacer(Modifier.height(8.dp))

            // Shutter Button
            Button(
                onClick = {
                    imageCapture.takePicture(
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                val rotated = image.toBitmap().rotate(image.imageInfo.rotationDegrees)
                                image.close()
                                onPhotoTaken(rotated)
                            }
                            override fun onError(exception: ImageCaptureException) {
                                Toast.makeText(context, "Capture failed", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                modifier = Modifier.size(72.dp)
            ) {}
        }
    }
}

@Composable
fun EditorScreen(photo: Bitmap, onRetake: () -> Unit) {
    val context = LocalContext.current
    var selectedFilter by remember { mutableStateOf("Normal") }

    val filterValues = getFilterMatrixValues(selectedFilter)

    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            bitmap = photo.asImageBitmap(),
            contentDescription = "Captured Photo",
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.colorMatrix(ColorMatrix(filterValues)),
            modifier = Modifier.weight(1f).fillMaxWidth()
        )

        // Film Look Selector
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            listOf("Normal", "Golden", "Moody", "B&W").forEach { name ->
                Button(
                    onClick = { selectedFilter = name },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selectedFilter == name) Color.White else Color.DarkGray,
                        contentColor = if (selectedFilter == name) Color.Black else Color.White
                    )
                ) {
                    Text(name, fontSize = 13.sp)
                }
            }
        }

        // Retake & Save Buttons
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 28.dp, start = 24.dp, end = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onRetake) {
                Text("Retake", color = Color.White)
            }
            Button(
                onClick = {
                    val filteredBitmap = applyFilterToBitmap(photo, filterValues)
                    val saved = saveBitmapToGallery(context, filteredBitmap)
                    val msg = if (saved) "Saved to Gallery!" else "Failed to save"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    if (saved) onRetake()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
            ) {
                Text("Save to Gallery")
            }
        }
    }
}

fun getFilterMatrixValues(filterName: String): FloatArray {
    return when (filterName) {
        "Golden" -> floatArrayOf(
            1.18f, 0f, 0f, 0f, 12f,
            0f, 1.06f, 0f, 0f, 6f,
            0f, 0f, 0.82f, 0f, -12f,
            0f, 0f, 0f, 1f, 0f
        )
        "Moody" -> floatArrayOf(
            0.90f, 0f, 0f, 0f, -8f,
            0f, 0.96f, 0f, 0f, -4f,
            0f, 0f, 1.08f, 0f, 6f,
            0f, 0f, 0f, 1f, 0f
        )
        "B&W" -> floatArrayOf(
            0.33f, 0.59f, 0.11f, 0f, 0f,
            0.33f, 0.59f, 0.11f, 0f, 0f,
            0.33f, 0.59f, 0.11f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        else -> floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    }
}

fun applyFilterToBitmap(source: Bitmap, matrixValues: FloatArray): Bitmap {
    val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(result)
    val paint = Paint().apply {
        colorFilter = ColorMatrixColorFilter(AndroidColorMatrix(matrixValues))
    }
    canvas.drawBitmap(source, 0f, 0f, paint)
    return result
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
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        true
    } catch (e: Exception) {
        false
    }
}

fun Bitmap.rotate(degrees: Int): Bitmap {
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}
