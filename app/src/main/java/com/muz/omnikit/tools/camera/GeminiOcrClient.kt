package com.muz.omnikit.tools.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import com.muz.omnikit.core.model.Language
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

data class OcrApiConfig(
    val apiKey: String = "",
    val model: String = GeminiOcrClient.DEFAULT_MODEL,
    val useAiMode: Boolean = false,
    val preserveLayout: Boolean = true
) {
    val hasApiKey: Boolean get() = apiKey.isNotBlank()
}

object GeminiOcrClient {
    private const val PREFS_NAME = "omnikit_ocr_ai_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_MODEL = "gemini_model"
    private const val KEY_USE_AI = "use_ai_mode"
    private const val KEY_PRESERVE_LAYOUT = "preserve_layout"

    const val DEFAULT_MODEL = "gemini-2.5-flash"
    private const val BASE_API_URL = "https://generativelanguage.googleapis.com/v1beta/models"

    fun loadConfig(context: Context): OcrApiConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return OcrApiConfig(
            apiKey = prefs.getString(KEY_API_KEY, "")?.trim().orEmpty(),
            model = prefs.getString(KEY_MODEL, DEFAULT_MODEL)?.trim()
                ?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL,
            useAiMode = prefs.getBoolean(KEY_USE_AI, false),
            preserveLayout = prefs.getBoolean(KEY_PRESERVE_LAYOUT, true)
        )
    }

    fun saveConfig(context: Context, config: OcrApiConfig) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_MODEL, config.model.trim().ifBlank { DEFAULT_MODEL })
            .putBoolean(KEY_USE_AI, config.useAiMode)
            .putBoolean(KEY_PRESERVE_LAYOUT, config.preserveLayout)
            .apply()
    }

    fun setUseAiMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_USE_AI, enabled)
            .apply()
    }

    fun rotateBitmapIfNeeded(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (normalized == 0) return bitmap
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    fun decodeBitmapFromUri(context: Context, uri: Uri, maxDimension: Int = 1440): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > maxDimension * 2 ||
                (bounds.outHeight / sampleSize) > maxDimension * 2
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            val exifRotation = readExifRotation(context, uri)
            val oriented = rotateBitmapIfNeeded(decoded, exifRotation)
            resizeIfNeeded(oriented, maxDimension)
        } catch (_: Exception) {
            null
        }
    }

    private fun readExifRotation(context: Context, uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun resizeIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val longest = maxOf(width, height)
        if (longest <= maxDimension) return bitmap

        val scale = maxDimension.toFloat() / longest.toFloat()
        val targetW = (width * scale).toInt().coerceAtLeast(1)
        val targetH = (height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    private fun bitmapToJpegBase64(bitmap: Bitmap, maxDimension: Int = 1440, quality: Int = 82): String {
        val working = resizeIfNeeded(bitmap, maxDimension)
        val baos = ByteArrayOutputStream()
        working.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        if (working !== bitmap) {
            working.recycle()
        }
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    suspend fun fetchAvailableModels(
        apiKey: String,
        lang: Language
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException(
                    lang.tr("Sila masukkan API Key terlebih dahulu.", "Please enter an API key first.")
                )
            )
        }

        var conn: HttpURLConnection? = null
        try {
            val url = URL("$BASE_API_URL?pageSize=100")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("x-goog-api-key", cleanKey)
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            val body = readResponseBody(conn, code in 200..299)
            if (code !in 200..299) {
                return@withContext Result.failure(
                    IOException(formatHttpError(code, body, lang))
                )
            }

            val json = JSONObject(body)
            val arr = json.optJSONArray("models") ?: JSONArray()
            val models = mutableListOf<String>()

            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val fullName = item.optString("name", "")
                val shortName = fullName.removePrefix("models/")
                val methods = item.optJSONArray("supportedGenerationMethods")
                var supportsGenerate = false
                if (methods != null) {
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") {
                            supportsGenerate = true
                            break
                        }
                    }
                }
                val lower = shortName.lowercase()
                if (supportsGenerate &&
                    lower.startsWith("gemini-") &&
                    !lower.contains("embedding") &&
                    !lower.contains("tts") &&
                    !lower.contains("image-generation")
                ) {
                    models.add(shortName)
                }
            }

            val sorted = models.distinct().sortedWith(
                compareByDescending<String> { it.contains("flash", ignoreCase = true) }
                    .thenByDescending { it }
            )
            Result.success(sorted)
        } catch (e: UnknownHostException) {
            Result.failure(
                IOException(
                    lang.tr(
                        "Tiada sambungan internet untuk menyemak model.",
                        "No internet connection to fetch models."
                    ),
                    e
                )
            )
        } catch (e: SocketTimeoutException) {
            Result.failure(
                IOException(
                    lang.tr(
                        "Sambungan tamat masa. Cuba lagi sebentar nanti.",
                        "Connection timed out. Please try again."
                    ),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun extractText(
        bitmap: Bitmap,
        config: OcrApiConfig,
        lang: Language
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = config.apiKey.trim()
        val cleanModel = config.model.trim().removePrefix("models/").ifBlank { DEFAULT_MODEL }

        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException(
                    lang.tr(
                        "API Key belum ditetapkan. Tekan ikon kunci di atas untuk masukkan Gemini API Key.",
                        "API Key is not set. Tap the key icon above to enter your Gemini API Key."
                    )
                )
            )
        }

        var conn: HttpURLConnection? = null
        try {
            val base64Image = bitmapToJpegBase64(bitmap)
            val prompt = if (config.preserveLayout) {
                "Extract ALL visible text from this image accurately, including printed text, handwriting, numbers, dates, and tables. " +
                    "Preserve the original reading order, line breaks, and alignment cleanly. " +
                    "Do NOT add any introduction, explanation, commentary, or markdown code fences. " +
                    "Output ONLY the extracted text. If no readable text exists, return an empty string."
            } else {
                "Extract ALL visible text from this image accurately, including printed text, handwriting, numbers, and dates as clean plain text. " +
                    "Join broken mid-sentence line wraps naturally without changing any words or numbers. " +
                    "Do NOT add any introduction, explanation, commentary, or markdown code fences. " +
                    "Output ONLY the extracted text. If no readable text exists, return an empty string."
            }

            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(JSONObject().put("text", prompt))
                                .put(
                                    JSONObject().put(
                                        "inline_data",
                                        JSONObject()
                                            .put("mime_type", "image/jpeg")
                                            .put("data", base64Image)
                                    )
                                )
                        )
                    )
                )
                put(
                    "generationConfig",
                    JSONObject().put("temperature", 0.0)
                )
            }

            val endpoint = URL("$BASE_API_URL/$cleanModel:generateContent")
            conn = (endpoint.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20_000
                readTimeout = 45_000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", cleanKey)
            }

            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }

            val code = conn.responseCode
            val body = readResponseBody(conn, code in 200..299)
            if (code !in 200..299) {
                return@withContext Result.failure(
                    IOException(formatHttpError(code, body, lang))
                )
            }

            val responseJson = JSONObject(body)
            val candidates = responseJson.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                return@withContext Result.success("")
            }

            val parts = candidates.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return@withContext Result.success("")

            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val partText = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                if (partText.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(partText)
                }
            }

            Result.success(stripMarkdownFences(sb.toString().trim()))
        } catch (e: UnknownHostException) {
            Result.failure(
                IOException(
                    lang.tr(
                        "Tiada sambungan internet. Tukar ke mod Offline (ML Kit) atau semak rangkaian anda.",
                        "No internet connection. Switch to Offline (ML Kit) mode or check your network."
                    ),
                    e
                )
            )
        } catch (e: SocketTimeoutException) {
            Result.failure(
                IOException(
                    lang.tr(
                        "Permintaan AI tamat masa. Cuba lagi dengan sambungan lebih stabil.",
                        "AI request timed out. Try again with a more stable connection."
                    ),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, isSuccess: Boolean): String {
        val stream = if (isSuccess) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun formatHttpError(code: Int, rawBody: String, lang: Language): String {
        val apiMsg = runCatching {
            JSONObject(rawBody).optJSONObject("error")?.optString("message", "").orEmpty()
        }.getOrDefault("")

        return when (code) {
            400 -> lang.tr(
                "Permintaan tidak sah (400): ${apiMsg.ifBlank { "Semak API Key atau nama model." }}",
                "Bad request (400): ${apiMsg.ifBlank { "Check your API Key or model name." }}"
            )
            401, 403 -> lang.tr(
                "API Key tidak sah atau tiada kebenaran ($code). Semak kunci di Tetapan.",
                "Invalid or unauthorized API Key ($code). Check your key in Settings."
            )
            404 -> lang.tr(
                "Model tidak ditemui (404). Buka Tetapan API dan tekan 'Muat Model Aktif'.",
                "Model not found (404). Open API Settings and tap 'Fetch Active Models'."
            )
            429 -> lang.tr(
                "Had kuota API dicapai (429). Tunggu sebentar atau tukar ke model Flash-Lite.",
                "API rate limit reached (429). Wait briefly or switch to a Flash-Lite model."
            )
            else -> lang.tr(
                "Ralat pelayan API ($code): ${apiMsg.ifBlank { "Cuba sebentar lagi." }}",
                "API server error ($code): ${apiMsg.ifBlank { "Please try again." }}"
            )
        }
    }

    private fun stripMarkdownFences(text: String): String {
        if (!text.startsWith("```")) return text
        val lines = text.lines()
        if (lines.size >= 2 && lines.last().trim() == "```") {
            return lines.subList(1, lines.size - 1).joinToString("\n").trim()
        }
        return text
    }
}
