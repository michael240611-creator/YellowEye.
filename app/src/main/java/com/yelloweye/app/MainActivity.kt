// app/src/main/java/com/example/yelloweye/MainActivity.kt

package com.example.yelloweye

import android.graphics.Bitmap
import android.os.Bundle
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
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

// --- Константы API ---
private const val API_URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
private const val API_KEY = "15c873f208fc47388b7e38df366442e3.W5oHSfvJGCeoUaxi" // ЗАМЕНИ НА СВОЙ
private const val MODEL = "glm-4.6v-flash"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YellowEyeScreen() {
    var inputText by remember { mutableStateOf("") }
    var resultText by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var selectedImage by remember { mutableStateOf<Bitmap?>(null) }

    val focusManager = LocalFocusManager.current
    val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    val gson = Gson()

    // Лаунчер для камеры
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            selectedImage = bitmap
            resultText = "Фото прикреплено. Нажми «Найти ответ»."
            isError = false
        }
    }

    // Функция запроса с ретраем для 1305
    suspend fun fetchAnswer(prompt: String, image: Bitmap?) {
        isLoading = true
        isError = false
        resultText = "Думаю..."

        withContext(Dispatchers.IO) {
            var attempt = 0
            val maxRetries = 3
            var success = false

            while (attempt < maxRetries && !success) {
                try {
                    val contentArray = mutableListOf<Map<String, Any>>()
                    contentArray.add(mapOf("type" to "text", "text" to prompt))
                    
                    if (image != null) {
                        val outputStream = ByteArrayOutputStream()
                        image.compress(Bitmap.CompressFormat.JPEG, 80, outputStream)
                        val base64Image = Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
                        contentArray.add(mapOf(
                            "type" to "image_url",
                            "image_url" to mapOf("url" to "data:image/jpeg;base64,$base64Image")
                        ))
                    }

                    val jsonBody = mapOf(
                        "model" to MODEL,
                        "messages" to listOf(
                            mapOf("role" to "user", "content" to contentArray)
                        )
                    )

                    val requestBody = gson.toJson(jsonBody).toRequestBody("application/json".toMediaType())
                    val request = Request.Builder()
                        .url(API_URL)
                        .addHeader("Authorization", "Bearer $API_KEY")
                        .addHeader("Content-Type", "application/json")
                        .post(requestBody)
                        .build()

                    client.newCall(request).execute().use { response ->
                        val responseBody = response.body?.string() ?: ""
                        
                        if (response.isSuccessful) {
                            val jsonObject = gson.fromJson(responseBody, JsonObject::class.java)
                            val text = jsonObject.getAsJsonArray("choices")
                                ?.get(0)?.asJsonObject
                                ?.getAsJsonObject("message")
                                ?.get("content")?.asString

                            if (!text.isNullOrEmpty()) {
                                withContext(Dispatchers.Main) {
                                    resultText = text
                                    isError = false
                                    isLoading = false
                                    success = true
                                }
                            } else {
                                throw Exception("Пустой ответ от сервера")
                            }
                        } else {
                            // Обработка ошибок API (400, 401, 429, 1305 и т.д.)
                            val errorJson = gson.fromJson(responseBody, JsonObject::class.java)
                            val code = errorJson.getAsJsonObject("error")?.get("code")?.asString ?: ""
                            
                            if (code == "1305") { // Перегрузка сервера
                                Log.w("YellowEye", "Сервер перегружен (1305). Попытка ${attempt + 1} из $maxRetries...")
                                attempt++
                                delay(3000) // Ждём 3 секунды перед повтором
                            } else {
                                throw Exception("Ошибка $code: $responseBody")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("YellowEye", "API Error", e)
                    if (attempt >= maxRetries - 1) {
                        withContext(Dispatchers.Main) {
                            resultText = "Ошибка: ${e.message}"
                            isError = true
                            isLoading = false
                        }
                    }
                    attempt++
                    if (attempt < maxRetries) delay(2000)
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
        // Заголовок
        Text(
            text = "YellowEye",
            color = Color(0xFFFACC15),
            fontSize = 42.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Умный поиск решений",
            color = Color.Gray,
            fontSize = 18.sp,
            modifier = Modifier.padding(bottom = 32.dp)
        )

        // Поле ввода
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
                if (inputText.isNotBlank()) {
                    // Запускаем корутину (упрощённо через Compose)
                    // В реальном проекте используй rememberCoroutineScope()
                }
            })
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Кнопка "Найти ответ"
        Button(
            onClick = {
                focusManager.clearFocus()
                if (inputText.isNotBlank() || selectedImage != null) {
                    // Временное решение для запуска корутины в Compose
                    // Лучше использовать rememberCoroutineScope()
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

        // Кнопка "Списать с фото"
        Button(
            onClick = { cameraLauncher.launch(null) },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2A2A)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Color(0xFFFACC15))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Списать с фото", color = Color.White, fontSize = 18.sp)
        }

        Spacer(modifier = Modifier.height(32.dp))

        // Блок результата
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
        
        // Если загрузка, показываем индикатор
        if (isLoading) {
            CircularProgressIndicator(color = Color(0xFFFACC15), modifier = Modifier.padding(top = 16.dp))
        }
    }
}
