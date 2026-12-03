// app/src/main/java/com/yelloweye/app/MainActivity.kt

package com.yelloweye.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212)
                ) {
                    YellowEyeScreen()
                }
            }
        }
    }
}

private const val API_URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YellowEyeScreen() {
    var inputText by remember { mutableStateOf("") }
    var resultText by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var selectedImage by remember { mutableStateOf<Bitmap?>(null) }

    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    
    val client = remember {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
    val gson = remember { Gson() }

    // Лаунчер камеры (получение снимка)
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            selectedImage = bitmap
            resultText = "Фото прикреплено. Нажми «Найти ответ»."
            isError = false
        }
    }

    // Лаунчер разрешений (запрос доступа к камере)
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            cameraLauncher.launch(null)
        } else {
            resultText = "Доступ к камере запрещен."
            isError = true
        }
    }

    // Функция запроса со стримингом (печать по буквам)
    suspend fun fetchAnswer(prompt: String, image: Bitmap?) {
        isLoading = true
        isError = false
        resultText = "Думаю..."

        withContext(Dispatchers.IO) {
            try {
                val contentArray = mutableListOf<Map<String, Any>>()
                contentArray.add(mapOf("type" to "text", "text" to prompt))
                
                if (image != null) {
                    val outputStream = ByteArrayOutputStream()
                    image.compress(Bitmap.CompressFormat.JPEG, 70, outputStream)
                    val base64Image = Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
                    contentArray.add(mapOf(
                        "type" to "image_url",
                        "image_url" to mapOf("url" to "data:image/jpeg;base64,$base64Image")
                    ))
                }

                // Выбираем модель: быстрая для текста, визуальная для фото
                val model = if (image != null) "glm-4.6v-flash" else "glm-4-flash"

                val jsonBody = mapOf(
                    "model" to model,
                    "messages" to listOf(
                        mapOf("role" to "system", "content" to "Отвечай максимально кратко. Только суть, без лишних слов."),
                        mapOf("role" to "user", "content" to contentArray)
                    ),
                    "max_tokens" to 100,     // Обрубает длинные ответы
                    "temperature" to 0.1,    // Убирает "творчество", ускоряет
                    "stream" to true         // Включает потоковую передачу
                )

                val requestBody = gson.toJson(jsonBody).toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url(API_URL)
                    .addHeader("Authorization", "Bearer ${getDecryptedKey()}")
                    .addHeader("Content-Type", "application/json")
                    .post(requestBody)
                    .build()

                // Асинхронный запрос + чтение по кускам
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
                                                        resultText = delta // Заменяем "Думаю..."
                                                        isFirstChunk = false
                                                    } else {
                                                        resultText += delta // Дописываем
                                                    }
                                                }
                                            }
                                        } catch (e: Exception) {
                                            Log.e("YellowEye", "JSON parse error: ${e.message}")
                                        }
                                    }
                                }
                            }
                            scope.launch(Dispatchers.Main) {
                                isLoading = false
                            }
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
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("YellowEye", color = Color(0xFFFACC15), fontSize = 42.sp, fontWeight = FontWeight.Bold)
        Text("Умный поиск решений", color = Color.Gray, fontSize = 18.sp, modifier = Modifier.padding(bottom = 32.dp))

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
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                focusManager.clearFocus()
                if (inputText.isNotBlank() && !isLoading) {
                    scope.launch { fetchAnswer(inputText, selectedImage) }
                }
            })
        )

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

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = {
                when {
                    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> {
                        cameraLauncher.launch(null)
                    }
                    else -> {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2A2A)),
            shape = RoundedCornerShape(16.dp),
            enabled = !isLoading
        ) {
            Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Color(0xFFFACC15))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Списать с фото", color = Color.White, fontSize = 18.sp)
        }

        Spacer(modifier = Modifier.height(32.dp))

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

// Расшифровка ключа
fun getDecryptedKey(): String {
    val enc = byteArrayOf(
        0x6B, 0x29, 0x1C, 0x0B, 0x6D, 0x2F, 0x19, 0x01, 0x6A, 0x24, 0x19, 0x50, 0x6E, 0x2B, 0x4C, 0x0B,
        0x62, 0x7E, 0x48, 0x56, 0x69, 0x24, 0x1B, 0x55, 0x69, 0x2A, 0x49, 0x07, 0x6E, 0x2E, 0x1A, 0x00,
        0x74, 0x4B, 0x4A, 0x5C, 0x12, 0x4F, 0x19, 0x45, 0x10, 0x5B, 0x3C, 0x56, 0x35, 0x49, 0x1E, 0x4B,
        0x33
    )
    val mask = byteArrayOf(0x5A, 0x1C, 0x7F, 0x33)
    return String(ByteArray(enc.size) { i -> (enc[i].toInt() xor mask[i % mask.size].toInt()).toByte() })
}
