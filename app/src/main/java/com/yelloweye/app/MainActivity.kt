// app/src/main/java/com/yelloweye/app/MainActivity.kt

package com.yelloweye.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.dnsoverhttps.DnsOverHttps // ДОБАВЛЕНО ДЛЯ ОБХОДА БЛОКИРОВКИ
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF121212)) {
                    YellowEyeApp()
                }
            }
        }
    }
}

private const val API_URL = "https://yelloweye-proxy.michael24061.workers.dev"

fun resizeBitmap(bitmap: Bitmap, maxSize: Int): Bitmap {
    val width = bitmap.width
    val height = bitmap.height
    val ratio = width.toFloat() / height.toFloat()
    val newWidth: Int
    val newHeight: Int
    if (ratio > 1) {
        newWidth = maxSize
        newHeight = (maxSize / ratio).toInt()
    } else {
        newWidth = (maxSize * ratio).toInt()
        newHeight = maxSize
    }
    return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
}

fun getBitmapFromUri(context: Context, uri: Uri): Bitmap? {
    return try {
        val inputStream: InputStream? = context.contentResolver.openInputStream(uri)
        val bitmap = BitmapFactory.decodeStream(inputStream)
        inputStream?.close()
        bitmap
    } catch (e: Exception) {
        Log.e("YellowEye", "Error loading image", e)
        null
    }
}

@Composable
fun YellowEyeApp() {
    var showCamera by remember { mutableStateOf(false) }
    var cropSource by remember { mutableStateOf<Bitmap?>(null) }
    var selectedImage by remember { mutableStateOf<Bitmap?>(null) }

    if (showCamera) {
        CameraScreen(
            onPhotoTaken = { bitmap ->
                showCamera = false
                cropSource = bitmap
            },
            onClose = { showCamera = false }
        )
    } else if (cropSource != null) {
        CropScreen(
            sourceBitmap = cropSource!!,
            onCropped = { cropped ->
                selectedImage = cropped
                cropSource = null
            },
            onCancel = { cropSource = null }
        )
    } else {
        YellowEyeScreen(
            onOpenCamera = { showCamera = true },
            selectedImage = selectedImage,
            onImageSelected = { selectedImage = it },
            onCropImage = { cropSource = it }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YellowEyeScreen(
    onOpenCamera: () -> Unit,
    selectedImage: Bitmap?,
    onImageSelected: (Bitmap?) -> Unit,
    onCropImage: (Bitmap) -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var resultText by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    
    val client = remember {
        // Настройка DoH (DNS over HTTPS) для обхода блокировок провайдера
        val bootstrapClient = OkHttpClient()
        val dns = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://1.1.1.1/dns-query".toHttpUrl())
            .build()

        OkHttpClient.Builder()
            .dns(dns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
    
    val gson = remember { Gson() }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) onOpenCamera()
        else {
            resultText = "Доступ к камере запрещен."
            isError = true
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            val bitmap = getBitmapFromUri(context, it)
            if (bitmap != null) {
                onCropImage(bitmap)
            }
        }
    }

    suspend fun fetchAnswer(prompt: String, image: Bitmap?) {
        isLoading = true
        isError = false
        resultText = "Думаю..."

        withContext(Dispatchers.IO) {
            try {
                val contentArray = mutableListOf<Map<String, Any>>()
                contentArray.add(mapOf("type" to "text", "text" to prompt))
                
                if (image != null) {
                    val resizedImage = resizeBitmap(image, 640)
                    val outputStream = ByteArrayOutputStream()
                    resizedImage.compress(Bitmap.CompressFormat.JPEG, 50, outputStream)
                    val base64Image = Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
                    contentArray.add(mapOf(
                        "type" to "image_url",
                        "image_url" to mapOf("url" to "data:image/jpeg;base64,$base64Image")
                    ))
                }

                val model = if (image != null) "glm-4.6v-flash" else "glm-4-flash"

                val jsonBody = mapOf(
                    "model" to model,
                    "messages" to listOf(
                        mapOf("role" to "system", "content" to "Отвечай максимально кратко. Только суть."),
                        mapOf("role" to "user", "content" to contentArray)
                    ),
                    "max_tokens" to 100,
                    "temperature" to 0.1,
                    "stream" to true
                )

                val requestBody = gson.toJson(jsonBody).toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url(API_URL)
                    .addHeader("Content-Type", "application/json")
                    .post(requestBody)
                    .build()

                client.newCall(request).enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        scope.launch(Dispatchers.Main) {
                            resultText = "Ошибка сети: ${e.message}"
                            isError = true
                            isLoading = false
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.body?.source()?.let { source ->
                            var isFirstChunk = true
                            while (!source.exhausted()) {
                                val line = source.readUtf8Line() ?: continue
                                if (line.startsWith("data: ")) {
                                    val data = line.removePrefix("data: ").trim()
                                    if (data == "[DONE]") break
                                    if (data.isNotEmpty() && data != "null") {
                                        try {
                                            val jsonObject = gson.fromJson(data, JsonObject::class.java)
                                            val delta = jsonObject.getAsJsonArray("choices")
                                                ?.get(0)?.asJsonObject
                                                ?.getAsJsonObject("delta")
                                                ?.get("content")?.asString
                                            
                                            if (!delta.isNullOrEmpty()) {
                                                scope.launch(Dispatchers.Main) {
                                                    if (isFirstChunk) {
                                                        resultText = delta
                                                        isFirstChunk = false
                                                    } else {
                                                        resultText += delta
                                                    }
                                                }
                                            }
                                        } catch (e: Exception) {}
                                    }
                                }
                            }
                            scope.launch(Dispatchers.Main) { isLoading = false }
                        }
                    }
                })
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    resultText = "Ошибка: ${e.message}"
                    isError = true
                    isLoading = false
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "YellowEye", 
                color = Color(0xFFFACC15), 
                fontSize = 42.sp, 
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "you", 
                color = Color.Red, 
                fontSize = 42.sp, 
                fontWeight = FontWeight.Bold
            )
        }
        
        Text("Умный поиск решений", color = Color.Gray, fontSize = 18.sp, modifier = Modifier.padding(bottom = 24.dp))

        if (selectedImage != null) {
            Box(modifier = Modifier.fillMaxWidth().height(250.dp).padding(bottom = 16.dp)) {
                ZoomableImage(
                    bitmap = selectedImage,
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = { onCropImage(selectedImage) },
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "Обрезать", tint = Color.White)
                }
            }
            TextButton(onClick = { onImageSelected(null) }) {
                Text("Удалить фото", color = Color.Red)
            }
        }

        OutlinedTextField(
            value = inputText,
            onValueChange = { inputText = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Введите задание\n(например, 2x2)", color = Color.Gray) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color.Gray) },
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color(0xFFFACC15),
                unfocusedBorderColor = Color.DarkGray,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White
            )
        )

        Spacer(modifier = Modifier.height(16.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    when {
                        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> onOpenCamera()
                        else -> permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                modifier = Modifier.weight(1f).height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2A2A)),
                shape = RoundedCornerShape(16.dp),
                enabled = !isLoading
            ) {
                Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Color(0xFFFACC15))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Камера", color = Color.White)
            }

            Button(
                onClick = { galleryLauncher.launch("image/*") },
                modifier = Modifier.weight(1f).height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2A2A)),
                shape = RoundedCornerShape(16.dp),
                enabled = !isLoading
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = Color(0xFFFACC15))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Галерея", color = Color.White)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = {
                focusManager.clearFocus()
                if ((inputText.isNotBlank() || selectedImage != null) && !isLoading) {
                    scope.launch { fetchAnswer(inputText, selectedImage) }
                }
            },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFACC15)),
            shape = RoundedCornerShape(16.dp),
            enabled = !isLoading
        ) {
            Text("Найти ответ", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }

        Spacer(modifier = Modifier.height(24.dp))

        if (resultText.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2A2A)),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(
                    text = resultText,
                    modifier = Modifier.padding(16.dp),
                    color = if (isError) Color.Red else Color.White,
                    fontSize = 16.sp
                )
            }
        }
        
        if (isLoading) {
            CircularProgressIndicator(color = Color(0xFFFACC15), modifier = Modifier.padding(top = 16.dp))
        }
    }
}

@Composable
fun CropScreen(
    sourceBitmap: Bitmap,
    onCropped: (Bitmap) -> Unit,
    onCancel: () -> Unit
) {
    var cropRect by remember { mutableStateOf<Rect?>(null) }
    var activeHandle by remember { mutableStateOf<String?>(null) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val containerWidth = constraints.maxWidth.toFloat()
        val containerHeight = constraints.maxHeight.toFloat()

        val imageAspect = sourceBitmap.width.toFloat() / sourceBitmap.height.toFloat()
        val containerAspect = containerWidth / containerHeight

        val displayRect = if (imageAspect > containerAspect) {
            val w = containerWidth
            val h = w / imageAspect
            val top = (containerHeight - h) / 2f
            Rect(0f, top, w, top + h)
        } else {
            val h = containerHeight
            val w = h * imageAspect
            val left = (containerWidth - w) / 2f
            Rect(left, 0f, left + w, h)
        }

        if (cropRect == null) {
            val margin = 0.1f
            cropRect = Rect(
                displayRect.left + displayRect.width * margin,
                displayRect.top + displayRect.height * margin,
                displayRect.right - displayRect.width * margin,
                displayRect.bottom - displayRect.height * margin
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            val rect = cropRect ?: return@detectDragGestures
                            val corners = mapOf(
                                "topLeft" to Offset(rect.left, rect.top),
                                "topRight" to Offset(rect.right, rect.top),
                                "bottomLeft" to Offset(rect.left, rect.bottom),
                                "bottomRight" to Offset(rect.right, rect.bottom)
                            )
                            activeHandle = corners.entries.minByOrNull { it.value.minus(offset).getDistance() }?.key
                        },
                        onDragEnd = { activeHandle = null },
                        onDragCancel = { activeHandle = null },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val rect = cropRect ?: return@detectDragGestures
                            val handle = activeHandle ?: return@detectDragGestures
                            val minSize = 100f
                            
                            var newLeft = rect.left
                            var newTop = rect.top
                            var newRight = rect.right
                            var newBottom = rect.bottom
                            
                            when (handle) {
                                "topLeft" -> { newLeft += dragAmount.x; newTop += dragAmount.y }
                                "topRight" -> { newRight += dragAmount.x; newTop += dragAmount.y }
                                "bottomLeft" -> { newLeft += dragAmount.x; newBottom += dragAmount.y }
                                "bottomRight" -> { newRight += dragAmount.x; newBottom += dragAmount.y }
                            }
                            
                            newLeft = newLeft.coerceIn(displayRect.left, newRight - minSize)
                            newTop = newTop.coerceIn(displayRect.top, newBottom - minSize)
                            newRight = newRight.coerceIn(newLeft + minSize, displayRect.right)
                            newBottom = newBottom.coerceIn(newTop + minSize, displayRect.bottom)
                            
                            cropRect = Rect(newLeft, newTop, newRight, newBottom)
                        }
                    )
                }
        ) {
            drawImage(
                image = sourceBitmap.asImageBitmap(),
                dstOffset = IntOffset(displayRect.left.toInt(), displayRect.top.toInt()),
                dstSize = IntSize(displayRect.width.toInt(), displayRect.height.toInt())
            )
            
            val rect = cropRect ?: return@Canvas
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(0f, 0f, size.width, size.height))
                addRect(rect)
            }
            drawPath(path, Color(0x99000000))
            
            drawRect(
                color = Color.White,
                topLeft = rect.topLeft,
                size = rect.size,
                style = Stroke(width = 3f)
            )
            
            val handleRadius = 12f
            listOf(
                Offset(rect.left, rect.top),
                Offset(rect.right, rect.top),
                Offset(rect.left, rect.bottom),
                Offset(rect.right, rect.bottom)
            ).forEach { corner ->
                drawCircle(Color.White, radius = handleRadius, center = corner)
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(24.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onCancel) {
                Text("Отмена", color = Color.White, fontSize = 18.sp)
            }
            Button(
                onClick = {
                    val rect = cropRect ?: return@Button
                    val scaleX = sourceBitmap.width / displayRect.width
                    val scaleY = sourceBitmap.height / displayRect.height
                    
                    val x = ((rect.left - displayRect.left) * scaleX).toInt().coerceIn(0, sourceBitmap.width - 1)
                    val y = ((rect.top - displayRect.top) * scaleY).toInt().coerceIn(0, sourceBitmap.height - 1)
                    val w = (rect.width * scaleX).toInt().coerceIn(1, sourceBitmap.width - x)
                    val h = (rect.height * scaleY).toInt().coerceIn(1, sourceBitmap.height - y)
                    
                    val cropped = Bitmap.createBitmap(sourceBitmap, x, y, w, h)
                    onCropped(cropped)
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFACC15))
            ) {
                Text("Применить", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun ZoomableImage(bitmap: Bitmap, modifier: Modifier = Modifier) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    if (scale > 1f) offset += pan
                    else offset = Offset.Zero
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                ),
            contentScale = ContentScale.Fit
        )
    }
}

@Composable
fun CameraScreen(onPhotoTaken: (Bitmap) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val imageCapture = remember { ImageCapture.Builder().build() }
    val previewView = remember { PreviewView(context) }
    var camera by remember { mutableStateOf<Camera?>(null) }

    LaunchedEffect(Unit) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            } catch (e: Exception) {
                Log.e("YellowEye", "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        val currentRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                        val maxRatio = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
                        val newRatio = (currentRatio * zoom).coerceIn(1f, maxRatio)
                        camera?.cameraControl?.setZoomRatio(newRatio)
                    }
                }
        )
        
        Button(
            onClick = {
                val photoFile = File(context.cacheDir, "photo.jpg")
                val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
                imageCapture.takePicture(
                    outputOptions,
                    cameraExecutor,
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                            val bitmap = BitmapFactory.decodeFile(photoFile.absolutePath)
                            onPhotoTaken(bitmap)
                        }
                        override fun onError(exception: ImageCaptureException) {
                            Log.e("YellowEye", "Photo capture failed: ${exception.message}", exception)
                        }
                    }
                )
            },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp).size(72.dp),
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = Color.White)
        ) {}

        TextButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).padding(16.dp)
        ) {
            Text("Отмена", color = Color.White, fontSize = 18.sp)
        }
    }
}
