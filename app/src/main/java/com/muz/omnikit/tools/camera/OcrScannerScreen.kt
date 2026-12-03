package com.muz.omnikit.tools.camera

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.muz.omnikit.core.model.Language
import com.muz.omnikit.ui.components.PermissionRequestCard
import com.muz.omnikit.ui.components.ToolScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Composable
fun OcrScannerScreen(
    lang: Language,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
    }

    var apiConfig by remember { mutableStateOf(GeminiOcrClient.loadConfig(context)) }
    var showApiSettings by remember { mutableStateOf(false) }

    var extractedText by remember { mutableStateOf("") }
    var lastEngineTag by remember { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }
    var liveAutoScan by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isErrorStatus by remember { mutableStateOf(false) }

    val singleCaptureTrigger = remember { AtomicBoolean(false) }
    val liveAutoRef = remember { AtomicBoolean(false) }
    val useAiModeRef = remember { AtomicBoolean(false) }
    liveAutoRef.set(liveAutoScan && !apiConfig.useAiMode)
    useAiModeRef.set(apiConfig.useAiMode)

    fun runAiExtraction(bitmap: Bitmap) {
        isProcessing = true
        statusMessage = lang.tr(
            "Menghantar gambar ke Gemini AI (${apiConfig.model})...",
            "Sending image to Gemini AI (${apiConfig.model})..."
        )
        isErrorStatus = false
        scope.launch {
            val result = try {
                GeminiOcrClient.extractText(bitmap, apiConfig, lang)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            isProcessing = false
            result.onSuccess { text ->
                if (text.isNotBlank()) {
                    extractedText = text
                    lastEngineTag = "AI • ${apiConfig.model}"
                    statusMessage = null
                    isErrorStatus = false
                } else {
                    statusMessage = lang.tr(
                        "Tiada teks jelas ditemui dalam gambar ini.",
                        "No clear text found in this image."
                    )
                    isErrorStatus = false
                }
            }.onFailure { err ->
                statusMessage = err.localizedMessage ?: lang.tr(
                    "Gagal memproses imbasan AI.",
                    "Failed to process AI scan."
                )
                isErrorStatus = true
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (apiConfig.useAiMode) {
            if (!apiConfig.hasApiKey) {
                showApiSettings = true
                return@rememberLauncherForActivityResult
            }
            isProcessing = true
            statusMessage = lang.tr("Menyediakan gambar...", "Preparing image...")
            isErrorStatus = false
            scope.launch {
                val bitmap = withContext(Dispatchers.IO) {
                    GeminiOcrClient.decodeBitmapFromUri(context, uri)
                }
                if (bitmap != null) {
                    runAiExtraction(bitmap)
                } else {
                    isProcessing = false
                    statusMessage = lang.tr(
                        "Gagal membaca fail gambar dari galeri.",
                        "Failed to read image from gallery."
                    )
                    isErrorStatus = true
                }
            }
        } else {
            isProcessing = true
            statusMessage = null
            isErrorStatus = false
            scope.launch {
                val text = withContext(Dispatchers.IO) { recognizeTextFromUri(context, uri) }
                isProcessing = false
                if (!text.isNullOrBlank()) {
                    extractedText = text
                    lastEngineTag = "Offline • ML Kit"
                    statusMessage = null
                    isErrorStatus = false
                } else {
                    statusMessage = lang.tr(
                        "Tiada teks jelas ditemui dalam gambar ini.",
                        "No clear text found in this image."
                    )
                    isErrorStatus = false
                }
            }
        }
    }

    val wordCount = remember(extractedText) {
        extractedText.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }

    ToolScaffold(
        title = lang.tr("Pengimbas Teks OCR", "OCR Text Scanner"),
        subtitle = if (apiConfig.useAiMode) {
            lang.tr("Mod AI Pro (Gemini API • Ketepatan Tinggi)", "AI Pro Mode (Gemini API • High Accuracy)")
        } else {
            lang.tr("Ekstrak teks 100% luar talian (ML Kit)", "100% offline text extraction (ML Kit)")
        },
        onBack = onBack,
        actions = {
            IconButton(onClick = { showApiSettings = true }) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = lang.tr("Tetapan API", "API Settings"),
                    tint = if (apiConfig.hasApiKey) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Hybrid Mode Switcher (Offline ML Kit vs AI Pro API)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !apiConfig.useAiMode,
                    onClick = {
                        if (apiConfig.useAiMode) {
                            apiConfig = apiConfig.copy(useAiMode = false)
                            GeminiOcrClient.setUseAiMode(context, false)
                            statusMessage = null
                        }
                    },
                    modifier = Modifier.weight(1f),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.WifiOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = {
                        Text(
                            text = lang.tr("Offline (ML Kit)", "Offline (ML Kit)"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )

                FilterChip(
                    selected = apiConfig.useAiMode,
                    onClick = {
                        liveAutoScan = false
                        if (!apiConfig.hasApiKey) {
                            showApiSettings = true
                        } else if (!apiConfig.useAiMode) {
                            apiConfig = apiConfig.copy(useAiMode = true)
                            GeminiOcrClient.setUseAiMode(context, true)
                            statusMessage = null
                        }
                    },
                    modifier = Modifier.weight(1f),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = {
                        Text(
                            text = lang.tr("AI Pro (API)", "AI Pro (API)"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }

            // Compact Active AI Model Info Bar
            if (apiConfig.useAiMode) {
                Surface(
                    onClick = { showApiSettings = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Gemini • ${apiConfig.model}",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = lang.tr("Tetapan", "Settings"),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            if (!hasCameraPerm) {
                PermissionRequestCard(
                    icon = Icons.Rounded.CameraAlt,
                    title = lang.tr("Kebenaran Kamera Diperlukan", "Camera Permission Needed"),
                    description = lang.tr(
                        "Benarkan akses kamera untuk mengimbas teks dari resit, papan tanda, atau dokumen secara langsung.",
                        "Allow camera access to scan text from receipts, signs, or documents live."
                    ),
                    buttonLabel = lang.tr("Benarkan Kamera", "Allow Camera"),
                    onRequest = { permLauncher.launch(Manifest.permission.CAMERA) }
                )
            } else {
                // CameraX Live Viewfinder
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.35f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    OcrCameraView(
                        torchOn = torchOn,
                        singleCaptureTrigger = singleCaptureTrigger,
                        liveAutoRef = liveAutoRef,
                        useAiModeRef = useAiModeRef,
                        onCameraBound = { cam ->
                            cameraRef = cam
                            hasTorch = cam.cameraInfo.hasFlashUnit()
                        },
                        onTextRecognized = { text ->
                            isProcessing = false
                            if (text.isNotBlank()) {
                                extractedText = text
                                lastEngineTag = "Offline • ML Kit"
                                statusMessage = null
                                isErrorStatus = false
                            } else if (!liveAutoScan) {
                                statusMessage = lang.tr(
                                    "Tiada teks dikesan. Halakan lebih dekat atau nyalakan flash.",
                                    "No text detected. Move closer or enable flash."
                                )
                                isErrorStatus = false
                            }
                        },
                        onBitmapCaptured = { bitmap ->
                            runAiExtraction(bitmap)
                        },
                        onError = { err ->
                            isProcessing = false
                            statusMessage = err
                            isErrorStatus = true
                        }
                    )

                    // Top Torch Button
                    if (hasTorch) {
                        IconButton(
                            onClick = {
                                val next = !torchOn
                                torchOn = next
                                cameraRef?.cameraControl?.enableTorch(next)
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .clip(CircleShape)
                                .background(if (torchOn) Color(0xFFFACC15) else Color.Black.copy(alpha = 0.55f))
                        ) {
                            Icon(
                                imageVector = if (torchOn) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                contentDescription = "Torch",
                                tint = if (torchOn) Color.Black else Color.White
                            )
                        }
                    }

                    // Mode Badge
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp),
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.65f)
                    ) {
                        val badgeText = when {
                            apiConfig.useAiMode -> lang.tr("✦ AI PRO (API)", "✦ AI PRO (API)")
                            liveAutoScan -> lang.tr("● IMBASAN LANGSUNG", "● LIVE AUTO SCAN")
                            else -> lang.tr("SEDIA TANGKAP", "TAP TO SCAN")
                        }
                        val badgeColor = when {
                            apiConfig.useAiMode -> Color(0xFF93C5FD)
                            liveAutoScan -> Color(0xFF10B981)
                            else -> Color.White
                        }
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }

                    if (isProcessing) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.4f)),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                // Scan Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            if (apiConfig.useAiMode && !apiConfig.hasApiKey) {
                                showApiSettings = true
                                return@Button
                            }
                            isProcessing = true
                            statusMessage = null
                            isErrorStatus = false
                            singleCaptureTrigger.set(true)
                        },
                        enabled = !isProcessing,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = if (apiConfig.useAiMode) Icons.Rounded.AutoAwesome else Icons.Rounded.DocumentScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (apiConfig.useAiMode) {
                                lang.tr("Tangkap & Imbas AI", "Capture & AI Scan")
                            } else {
                                lang.tr("Tangkap & Baca Teks", "Scan Frame")
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (!apiConfig.useAiMode) {
                        FilterChip(
                            selected = liveAutoScan,
                            onClick = { liveAutoScan = !liveAutoScan },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text(lang.tr("Auto", "Live")) }
                        )
                    }
                }
            }

            // Pick Image from Gallery
            OutlinedButton(
                onClick = { galleryLauncher.launch("image/*") },
                enabled = !isProcessing,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (apiConfig.useAiMode) {
                        lang.tr("Ekstrak Teks dari Galeri (AI Pro)", "Extract Text from Gallery (AI Pro)")
                    } else {
                        lang.tr("Ekstrak Teks dari Galeri", "Extract Text from Gallery")
                    }
                )
            }

            if (!statusMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isErrorStatus) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Text(
                        text = statusMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isErrorStatus) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Extracted Editable Result Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = lang.tr("Hasil Teks Diekstrak", "Extracted Text"),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (!lastEngineTag.isNullOrBlank() && extractedText.isNotBlank()) {
                                Text(
                                    text = lastEngineTag!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Text(
                            text = "$wordCount ${lang.tr("perkataan", "words")} • ${extractedText.length} ${lang.tr("aksara", "chars")}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    OutlinedTextField(
                        value = extractedText,
                        onValueChange = { extractedText = it },
                        placeholder = {
                            Text(
                                lang.tr(
                                    "Teks yang dikesan akan muncul di sini dan boleh disunting terus...",
                                    "Detected text will appear here and can be edited directly..."
                                )
                            )
                        },
                        minLines = 5,
                        maxLines = 14,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (extractedText.isNotBlank()) {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("OCR Text", extractedText))
                                    Toast.makeText(context, lang.tr("Teks disalin!", "Text copied!"), Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = extractedText.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(lang.tr("Salin", "Copy"))
                        }

                        OutlinedButton(
                            onClick = {
                                if (extractedText.isNotBlank()) {
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, extractedText)
                                    }
                                    context.startActivity(Intent.createChooser(intent, lang.tr("Kongsi Teks", "Share Text")))
                                }
                            },
                            enabled = extractedText.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(lang.tr("Kongsi", "Share"))
                        }

                        IconButton(
                            onClick = {
                                extractedText = ""
                                lastEngineTag = null
                            },
                            enabled = extractedText.isNotBlank()
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = lang.tr("Padam", "Clear"))
                        }
                    }
                }
            }
        }
    }

    if (showApiSettings) {
        OcrApiSettingsDialog(
            lang = lang,
            initialConfig = apiConfig,
            onDismiss = { showApiSettings = false },
            onSave = { updated ->
                val finalConfig = if (updated.hasApiKey) {
                    updated.copy(useAiMode = true)
                } else {
                    updated.copy(useAiMode = false)
                }
                apiConfig = finalConfig
                GeminiOcrClient.saveConfig(context, finalConfig)
                if (finalConfig.useAiMode) liveAutoScan = false
                showApiSettings = false
                Toast.makeText(
                    context,
                    lang.tr("Tetapan API disimpan!", "API settings saved!"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }
}

@Composable
private fun OcrApiSettingsDialog(
    lang: Language,
    initialConfig: OcrApiConfig,
    onDismiss: () -> Unit,
    onSave: (OcrApiConfig) -> Unit
) {
    val scope = rememberCoroutineScope()
    var apiKeyInput by remember { mutableStateOf(initialConfig.apiKey) }
    var modelInput by remember { mutableStateOf(initialConfig.model) }
    var preserveLayout by remember { mutableStateOf(initialConfig.preserveLayout) }
    var showKey by remember { mutableStateOf(false) }

    var isFetchingModels by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = lang.tr("Tetapan API Gemini OCR", "Gemini OCR API Settings"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = lang.tr(
                        "Masukkan Gemini API Key dari Google AI Studio untuk bacaan tulisan tangan, resit pudar, dan jadual dengan lebih tepat. Kunci disimpan secara lokal dalam peranti sahaja.",
                        "Enter a Gemini API Key from Google AI Studio for accurate handwriting, faded receipts, and tables. Stored locally on device only."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("Gemini API Key") },
                    placeholder = { Text("AIza...") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedTextField(
                    value = modelInput,
                    onValueChange = { modelInput = it },
                    label = { Text(lang.tr("Nama Model", "Model Name")) },
                    placeholder = { Text(GeminiOcrClient.DEFAULT_MODEL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                OutlinedButton(
                    onClick = {
                        isFetchingModels = true
                        fetchMessage = null
                        scope.launch {
                            val res = GeminiOcrClient.fetchAvailableModels(apiKeyInput, lang)
                            isFetchingModels = false
                            res.onSuccess { list ->
                                fetchedModels = list
                                if (list.isNotEmpty()) {
                                    fetchMessage = lang.tr(
                                        "Jumpa ${list.size} model aktif. Tekan satu untuk pilih:",
                                        "Found ${list.size} active models. Tap one to select:"
                                    )
                                } else {
                                    fetchMessage = lang.tr(
                                        "Tiada model Gemini aktif ditemui untuk kunci ini.",
                                        "No active Gemini models found for this key."
                                    )
                                }
                            }.onFailure { err ->
                                fetchMessage = err.localizedMessage
                            }
                        }
                    },
                    enabled = !isFetchingModels && apiKeyInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isFetchingModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(lang.tr("Muat Model Aktif dari API", "Fetch Active Models from API"))
                }

                if (!fetchMessage.isNullOrBlank()) {
                    Text(
                        text = fetchMessage!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (fetchedModels.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        fetchedModels.take(12).forEach { modelName ->
                            SuggestionChip(
                                onClick = { modelInput = modelName },
                                label = {
                                    Text(
                                        text = modelName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = lang.tr("Kekalkan Susunan Asal", "Preserve Layout"),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = lang.tr(
                                "Ikut baris & kolum asal (sesuai untuk resit/jadual)",
                                "Keep original lines & columns (best for receipts/tables)"
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preserveLayout,
                        onCheckedChange = { preserveLayout = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        OcrApiConfig(
                            apiKey = apiKeyInput.trim(),
                            model = modelInput.trim().ifBlank { GeminiOcrClient.DEFAULT_MODEL },
                            useAiMode = apiKeyInput.isNotBlank(),
                            preserveLayout = preserveLayout
                        )
                    )
                }
            ) {
                Text(lang.tr("Simpan", "Save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(lang.tr("Batal", "Cancel"))
            }
        }
    )
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun OcrCameraView(
    torchOn: Boolean,
    singleCaptureTrigger: AtomicBoolean,
    liveAutoRef: AtomicBoolean,
    useAiModeRef: AtomicBoolean,
    onCameraBound: (Camera) -> Unit,
    onTextRecognized: (String) -> Unit,
    onBitmapCaptured: (Bitmap) -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val busy = remember { AtomicBoolean(false) }
    val lastLiveScanMs = remember { AtomicLong(0L) }
    val recognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var boundProvider: ProcessCameraProvider? = null

        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                boundProvider = provider
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 960),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(executor) { imageProxy ->
                    val aiMode = useAiModeRef.get()
                    val manual = singleCaptureTrigger.compareAndSet(true, false)
                    val now = System.currentTimeMillis()
                    val autoDue = !aiMode && liveAutoRef.get() && (now - lastLiveScanMs.get() >= 900L)

                    if ((!manual && !autoDue) || !busy.compareAndSet(false, true)) {
                        imageProxy.close()
                        return@setAnalyzer
                    }

                    if (aiMode) {
                        try {
                            val rotation = imageProxy.imageInfo.rotationDegrees
                            val rawBitmap = imageProxy.toBitmap()
                            val oriented = GeminiOcrClient.rotateBitmapIfNeeded(rawBitmap, rotation)
                            ContextCompat.getMainExecutor(context).execute {
                                onBitmapCaptured(oriented)
                            }
                        } catch (e: Exception) {
                            ContextCompat.getMainExecutor(context).execute {
                                onError(e.localizedMessage ?: "Capture error")
                            }
                        } finally {
                            busy.set(false)
                            imageProxy.close()
                        }
                        return@setAnalyzer
                    }

                    val mediaImage = imageProxy.image
                    if (mediaImage == null) {
                        busy.set(false)
                        imageProxy.close()
                        return@setAnalyzer
                    }
                    if (autoDue) lastLiveScanMs.set(now)

                    val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                    recognizer.process(input)
                        .addOnSuccessListener { visionText ->
                            val result = visionText.text.trim()
                            ContextCompat.getMainExecutor(context).execute {
                                onTextRecognized(result)
                            }
                        }
                        .addOnFailureListener { e ->
                            ContextCompat.getMainExecutor(context).execute {
                                onError(e.localizedMessage ?: "OCR error")
                            }
                        }
                        .addOnCompleteListener {
                            busy.set(false)
                            imageProxy.close()
                        }
                }

                provider.unbindAll()
                val cam = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                cam.cameraControl.enableTorch(torchOn)
                onCameraBound(cam)
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Camera error")
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            runCatching { boundProvider?.unbindAll() }
            runCatching { recognizer.close() }
            runCatching { executor.shutdown() }
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

private suspend fun recognizeTextFromUri(context: Context, uri: Uri): String? {
    return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        try {
            val input = InputImage.fromFilePath(context, uri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(input)
                .addOnSuccessListener { visionText ->
                    recognizer.close()
                    if (cont.isActive) cont.resumeWith(Result.success(visionText.text.trim()))
                }
                .addOnFailureListener {
                    recognizer.close()
                    if (cont.isActive) cont.resumeWith(Result.success(null))
                }
        } catch (_: Exception) {
            if (cont.isActive) cont.resumeWith(Result.success(null))
        }
    }
}
