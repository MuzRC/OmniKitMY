package com.muz.omnikit.tools.network

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.muz.omnikit.core.model.Language
import com.muz.omnikit.ui.components.ToolScaffold
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WifiDropScreen(
    lang: Language,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by WifiDropStateHolder.state.collectAsStateWithLifecycle()
    var showQr by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        WifiDropStateHolder.refreshEndpoints(context)
    }

    // Request POST_NOTIFICATIONS on Android 13+ before starting Foreground Service
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        WifiDropStateHolder.refreshEndpoints(context)
        WifiDropService.startServer(context, WifiDropStateHolder.state.value.selectedIpOverride)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            WifiDropStateHolder.addSharedFiles(context, uris)
            WifiDropService.refreshNotification(context)
        }
    }

    val triggerStartServer = {
        WifiDropStateHolder.clearError()
        WifiDropStateHolder.refreshEndpoints(context)
        val needsNotifPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED

        if (needsNotifPerm) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            WifiDropService.startServer(context, WifiDropStateHolder.state.value.selectedIpOverride)
        }
    }

    val triggerStopAndExit = {
        WifiDropService.stopServer(context)
        onBack()
    }

    ToolScaffold(
        title = lang.tr("Wi-Fi Drop", "Wi-Fi Drop"),
        subtitle = lang.tr(
            "Pelayan LAN Hotspot/Wi-Fi • 0 MB Data SIM",
            "Hotspot/Wi-Fi LAN Host • 0 MB SIM Data"
        ),
        onBack = onBack,
        actions = {
            IconButton(onClick = { WifiDropStateHolder.refreshEndpoints(context) }) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = lang.tr("Imbas semula IP", "Refresh IP")
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // === SERVER STATUS & ADDRESS CARD ===
            ServerStatusCard(
                lang = lang,
                state = state,
                showQr = showQr,
                onToggleQr = { showQr = !showQr },
                onCopyUrl = { url ->
                    copyToClipboard(context, "Wi-Fi Drop URL", url)
                    Toast.makeText(
                        context,
                        lang.tr("Alamat URL disalin!", "URL copied!"),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onSelectEndpoint = { ip -> WifiDropStateHolder.selectPreferredIp(ip) },
                onRefreshEndpoints = { WifiDropStateHolder.refreshEndpoints(context) },
                onStart = triggerStartServer,
                onStopOnly = { WifiDropService.stopServer(context) },
                onStopAndExit = triggerStopAndExit
            )

            // === LIVE TRANSFER PROGRESS CARD ===
            state.activeTransfer?.let { transfer ->
                ActiveTransferCard(lang = lang, transfer = transfer)
            }

            // === SECURITY (4-DIGIT PIN) & AUTO-STOP CARD ===
            SecurityAndTimerCard(
                lang = lang,
                state = state,
                onTogglePin = { enabled ->
                    WifiDropStateHolder.setPinEnabled(enabled)
                    WifiDropService.refreshNotification(context)
                },
                onRegeneratePin = {
                    WifiDropService.regeneratePin(context)
                    Toast.makeText(
                        context,
                        lang.tr("PIN baru dijana (sesi lama dikunci)", "New PIN generated (old sessions locked)"),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onToggleAutoStop = { enabled ->
                    WifiDropStateHolder.setAutoStopEnabled(enabled)
                }
            )

            // === SHARED FILES (PHONE -> LAPTOP) ===
            SharedFilesCard(
                lang = lang,
                files = state.sharedFiles,
                onAddFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                onRemoveFile = { id ->
                    WifiDropStateHolder.removeSharedFile(id)
                    WifiDropService.refreshNotification(context)
                },
                onClearAll = {
                    WifiDropStateHolder.clearSharedFiles()
                    WifiDropService.refreshNotification(context)
                }
            )

            // === RECEIVED FILES LOG (LAPTOP -> PHONE) ===
            ReceivedFilesCard(
                lang = lang,
                files = state.receivedFiles,
                onOpenFile = { file -> openReceivedFile(context, file, lang) },
                onClearLog = { WifiDropStateHolder.clearReceivedLog() }
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ServerStatusCard(
    lang: Language,
    state: WifiDropUiState,
    showQr: Boolean,
    onToggleQr: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onSelectEndpoint: (String) -> Unit,
    onRefreshEndpoints: () -> Unit,
    onStart: () -> Unit,
    onStopOnly: () -> Unit,
    onStopAndExit: () -> Unit
) {
    val activeColor = Color(0xFF10B981)
    val idleColor = MaterialTheme.colorScheme.onSurfaceVariant

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (state.isRunning) activeColor else idleColor.copy(alpha = 0.4f))
                    )
                    Column {
                        Text(
                            text = if (state.isRunning) {
                                lang.tr("Pelayan Aktif (Foreground)", "Server Active (Foreground)")
                            } else {
                                lang.tr("Pelayan Ditutup (Port Selamat)", "Server Stopped (Port Closed)")
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.isRunning) {
                                lang.tr(
                                    "Kekal hidup walaupun skrin padam • Sesi: ${state.connectedSessionsCount}",
                                    "Stays alive with screen off • Sessions: ${state.connectedSessionsCount}"
                                )
                            } else {
                                lang.tr(
                                    "Hanya guna IP Hotspot/Wi-Fi (IP SIM card disekat)",
                                    "Strictly uses Hotspot/Wi-Fi IP (SIM card IP blocked)"
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.WifiTethering,
                    contentDescription = null,
                    tint = if (state.isRunning) activeColor else MaterialTheme.colorScheme.primary
                )
            }

            // Auto-stop notice
            if (!state.isRunning && state.lastStatusNote == "AUTO_STOPPED") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = lang.tr(
                            "Pelayan ditutup automatik selepas ${state.autoStopMinutes} minit tiada aktiviti.",
                            "Server auto-stopped after ${state.autoStopMinutes} min idle."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }

            // Error banner (Hotspot/Wi-Fi not enabled yet)
            if (!state.lastError.isNullOrBlank()) {
                val msg = if (state.lastError == "NO_LAN_IP") {
                    lang.tr(
                        "Tiada alamat IP Hotspot/Wi-Fi dikesan. Sila hidupkan Hotspot telefon atau sambung ke Wi-Fi dahulu (IP SIM card disekat).",
                        "No Hotspot/Wi-Fi LAN IP detected. Please turn on Phone Hotspot or connect to Wi-Fi first (SIM card IP is blocked)."
                    )
                } else {
                    state.lastError
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            if (state.isRunning && !state.serverUrl.isNullOrBlank()) {
                val url = state.serverUrl!!
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                        .border(1.dp, activeColor.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = lang.tr(
                            "Buka alamat ini di browser laptop anda:",
                            "Open this address in your laptop browser:"
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = url,
                        style = MaterialTheme.typography.titleLarge,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "${if (state.isHotspotInterface) "Hotspot" else "Wi-Fi LAN"} • ${state.boundInterface ?: "lan"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = activeColor,
                        fontWeight = FontWeight.SemiBold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { onCopyUrl(url) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(lang.tr("Salin URL", "Copy URL"))
                        }
                        OutlinedButton(
                            onClick = onToggleQr,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (showQr) lang.tr("Tutup QR", "Hide QR") else lang.tr("Kod QR", "QR Code"))
                        }
                    }

                    if (showQr) {
                        val qrBitmap = remember(url) { generateQrBitmap(url, 520) }
                        if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "QR URL",
                                    modifier = Modifier
                                        .size(190.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color.White)
                                        .padding(10.dp)
                                )
                            }
                        }
                    }
                }

                // Stop buttons (Stop Only + Prominent Stop & Exit to close port cleanly)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onStopOnly,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(lang.tr("Henti", "Stop"))
                    }
                    Button(
                        onClick = onStopAndExit,
                        modifier = Modifier.weight(1.35f),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = lang.tr("Henti & Keluar", "Stop & Exit"),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                // Detected local Hotspot / Wi-Fi LAN interfaces preview before starting
                if (state.availableEndpoints.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = lang.tr(
                                "Antaramuka LAN Hotspot / Wi-Fi dikesan:",
                                "Detected Hotspot / Wi-Fi LAN interfaces:"
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val selectedIp = state.selectedIpOverride ?: state.availableEndpoints.first().ipAddress
                        state.availableEndpoints.forEach { ep ->
                            val isSelected = ep.ipAddress == selectedIp
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                        }
                                    )
                                    .border(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant
                                        },
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { onSelectEndpoint(ep.ipAddress) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        text = ep.ipAddress,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    Text(
                                        text = ep.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = lang.tr(
                                "Hidupkan Hotspot telefon, sambung laptop, kemudian tekan Mula.",
                                "Turn on Phone Hotspot, connect laptop, then tap Start."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRefreshEndpoints) {
                            Text(lang.tr("Semak IP", "Scan IP"))
                        }
                    }
                }

                Button(
                    onClick = onStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.WifiTethering, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = lang.tr("Mula Pelayan (Host LAN)", "Start Host Server (LAN)"),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveTransferCard(
    lang: Language,
    transfer: ActiveTransferProgress
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (transfer.direction == TransferDirection.UPLOAD_TO_PHONE) {
                        lang.tr("Menerima dari Laptop...", "Receiving from Laptop...")
                    } else {
                        lang.tr("Menghantar ke Laptop...", "Sending to Laptop...")
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${transfer.percent}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = transfer.fileName,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            LinearProgressIndicator(
                progress = { transfer.percent / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(99.dp))
            )
            Text(
                text = "${WifiDropNetworkUtils.formatBytes(transfer.transferredBytes)} / ${WifiDropNetworkUtils.formatBytes(transfer.totalBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SecurityAndTimerCard(
    lang: Language,
    state: WifiDropUiState,
    onTogglePin: (Boolean) -> Unit,
    onRegeneratePin: () -> Unit,
    onToggleAutoStop: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (state.pinEnabled) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = if (state.pinEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column {
                        Text(
                            text = lang.tr("Kunci PIN 4-Digit", "4-Digit PIN Lock"),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = lang.tr(
                                "Laptop wajib masukkan PIN sebelum pindah fail",
                                "Laptop must enter PIN before transferring files"
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = state.pinEnabled,
                    onCheckedChange = onTogglePin
                )
            }

            if (state.pinEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = lang.tr("PIN Sesi Semasa", "Current Session PIN"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = state.pinCode.toCharArray().joinToString(" "),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    FilledTonalButton(
                        onClick = onRegeneratePin,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(lang.tr("Jana Baru", "New PIN"))
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Column {
                        Text(
                            text = lang.tr(
                                "Auto-Tutup Port (${state.autoStopMinutes} minit)",
                                "Auto-Close Port (${state.autoStopMinutes} min idle)"
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = lang.tr(
                                "Tutup pelayan sendiri jika terlupa tekan Henti",
                                "Automatically closes port if left idle"
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = state.autoStopEnabled,
                    onCheckedChange = onToggleAutoStop
                )
            }
        }
    }
}

@Composable
private fun SharedFilesCard(
    lang: Language,
    files: List<WifiDropSharedFile>,
    onAddFiles: () -> Unit,
    onRemoveFile: (String) -> Unit,
    onClearAll: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.UploadFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = lang.tr("Kongsi ke Laptop (${files.size})", "Share to Laptop (${files.size})"),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = lang.tr("Telefon → Laptop", "Phone → Laptop"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (files.isNotEmpty()) {
                        IconButton(onClick = onClearAll) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = lang.tr("Kosongkan", "Clear")
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onAddFiles,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(lang.tr("Pilih Fail", "Pick Files"))
                    }
                }
            }

            if (files.isEmpty()) {
                Text(
                    text = lang.tr(
                        "Tiada fail dipilih lagi. Tekan 'Pilih Fail' jika mahu laptop muat turun fail dari telefon.",
                        "No files selected yet. Tap 'Pick Files' to let your laptop download files from this phone."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                files.forEach { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${WifiDropNetworkUtils.formatBytes(file.sizeBytes)} • ${lang.tr("Dimuat turun", "Downloaded")} ${file.downloadCount}x",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onRemoveFile(file.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = lang.tr("Buang", "Remove"),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceivedFilesCard(
    lang: Language,
    files: List<WifiDropReceivedFile>,
    onOpenFile: (WifiDropReceivedFile) -> Unit,
    onClearLog: () -> Unit
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DownloadDone,
                        contentDescription = null,
                        tint = Color(0xFF10B981)
                    )
                    Column {
                        Text(
                            text = lang.tr("Diterima dari Laptop (${files.size})", "Received from Laptop (${files.size})"),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = lang.tr("Disimpan ke Downloads/OmniKitMY", "Saved to Downloads/OmniKitMY"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (files.isNotEmpty()) {
                    TextButton(onClick = onClearLog) {
                        Text(lang.tr("Padam Log", "Clear Log"))
                    }
                }
            }

            if (files.isEmpty()) {
                Text(
                    text = lang.tr(
                        "Fail yang dihantar dari browser laptop akan terus masuk ke folder Downloads/OmniKitMY dan dipaparkan di sini.",
                        "Files uploaded from your laptop browser are saved straight to Downloads/OmniKitMY and listed here."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                files.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .clickable(enabled = item.savedUri != null) { onOpenFile(item) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${WifiDropNetworkUtils.formatBytes(item.sizeBytes)} • ${timeFmt.format(Date(item.receivedAtMs))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (item.savedUri != null) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = lang.tr("Buka fail", "Open file"),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun openReceivedFile(context: Context, file: WifiDropReceivedFile, lang: Language) {
    val uri = file.savedUri ?: return
    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, file.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val opened = runCatching {
        context.startActivity(Intent.createChooser(viewIntent, file.displayName))
        true
    }.getOrDefault(false)

    if (!opened) {
        Toast.makeText(
            context,
            lang.tr(
                "Fail disimpan dalam Downloads/OmniKitMY",
                "File saved inside Downloads/OmniKitMY"
            ),
            Toast.LENGTH_SHORT
        ).show()
    }
}

private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
    return runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (y in 0 until sizePx) {
            for (x in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix.get(x, y)) 0xFF0A1222.toInt() else 0xFFFFFFFF.toInt())
            }
        }
        bmp
    }.getOrNull()
}
