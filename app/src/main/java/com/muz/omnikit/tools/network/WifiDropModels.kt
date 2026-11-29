package com.muz.omnikit.tools.network

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

data class WifiDropLanEndpoint(
    val interfaceName: String,
    val ipAddress: String,
    val isHotspot: Boolean
) {
    val label: String
        get() = if (isHotspot) "Hotspot ($interfaceName)" else "Wi-Fi LAN ($interfaceName)"
}

data class WifiDropSharedFile(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(10),
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val downloadCount: Int = 0
)

data class WifiDropReceivedFile(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(10),
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val savedUri: Uri?,
    val receivedAtMs: Long = System.currentTimeMillis()
)

enum class TransferDirection {
    UPLOAD_TO_PHONE,
    DOWNLOAD_TO_PC
}

data class ActiveTransferProgress(
    val direction: TransferDirection,
    val fileName: String,
    val transferredBytes: Long,
    val totalBytes: Long
) {
    val percent: Int
        get() = if (totalBytes > 0L) {
            ((transferredBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            0
        }
}

data class WifiDropUiState(
    val isRunning: Boolean = false,
    val boundIp: String? = null,
    val boundInterface: String? = null,
    val isHotspotInterface: Boolean = false,
    val boundPort: Int = 0,
    val pinEnabled: Boolean = true,
    val pinCode: String = WifiDropNetworkUtils.generatePin(),
    val autoStopEnabled: Boolean = true,
    val autoStopMinutes: Int = 15,
    val availableEndpoints: List<WifiDropLanEndpoint> = emptyList(),
    val selectedIpOverride: String? = null,
    val sharedFiles: List<WifiDropSharedFile> = emptyList(),
    val receivedFiles: List<WifiDropReceivedFile> = emptyList(),
    val activeTransfer: ActiveTransferProgress? = null,
    val connectedSessionsCount: Int = 0,
    val lastError: String? = null,
    val lastStatusNote: String? = null
) {
    val serverUrl: String?
        get() = if (isRunning && !boundIp.isNullOrBlank() && boundPort > 0) {
            "http://$boundIp:$boundPort"
        } else {
            null
        }
}

object WifiDropStateHolder {
    private val _state = MutableStateFlow(WifiDropUiState())
    val state: StateFlow<WifiDropUiState> = _state.asStateFlow()

    fun update(transform: (WifiDropUiState) -> WifiDropUiState) {
        _state.update(transform)
    }

    fun refreshEndpoints() {
        val detected = WifiDropNetworkUtils.detectHost192Endpoints()
        _state.update { cur ->
            val validOverride = cur.selectedIpOverride?.takeIf { ip ->
                detected.any { it.ipAddress == ip }
            }
            cur.copy(
                availableEndpoints = detected,
                selectedIpOverride = validOverride
            )
        }
    }

    fun selectPreferredIp(ip: String?) {
        _state.update { it.copy(selectedIpOverride = ip) }
    }

    fun setPinEnabled(enabled: Boolean) {
        _state.update { it.copy(pinEnabled = enabled) }
    }

    fun regeneratePin(): String {
        val newPin = WifiDropNetworkUtils.generatePin()
        _state.update { it.copy(pinCode = newPin) }
        return newPin
    }

    fun setAutoStopEnabled(enabled: Boolean) {
        _state.update { it.copy(autoStopEnabled = enabled) }
    }

    fun addSharedFiles(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val newEntries = uris.map { uri ->
            WifiDropNetworkUtils.inspectUri(context, uri)
        }
        _state.update { cur ->
            val existingUris = cur.sharedFiles.map { it.uri }.toSet()
            val deduped = newEntries.filterNot { it.uri in existingUris }
            cur.copy(sharedFiles = deduped + cur.sharedFiles)
        }
    }

    fun removeSharedFile(id: String) {
        _state.update { cur ->
            cur.copy(sharedFiles = cur.sharedFiles.filterNot { it.id == id })
        }
    }

    fun clearSharedFiles() {
        _state.update { it.copy(sharedFiles = emptyList()) }
    }

    fun incrementSharedDownloadCount(id: String) {
        _state.update { cur ->
            cur.copy(
                sharedFiles = cur.sharedFiles.map { item ->
                    if (item.id == id) item.copy(downloadCount = item.downloadCount + 1) else item
                }
            )
        }
    }

    fun addReceivedFile(entry: WifiDropReceivedFile) {
        _state.update { cur ->
            cur.copy(receivedFiles = listOf(entry) + cur.receivedFiles.take(49))
        }
    }

    fun clearReceivedLog() {
        _state.update { it.copy(receivedFiles = emptyList()) }
    }

    fun clearError() {
        _state.update { it.copy(lastError = null) }
    }
}

object WifiDropNetworkUtils {
    private val secureRandom = SecureRandom()

    // Cellular, VPN, and tunnel interfaces that must NEVER be used to host Wi-Fi Drop
    private val blockedInterfaceMarkers = listOf(
        "rmnet",
        "ccmni",
        "pdp",
        "wwan",
        "clat",
        "tun",
        "tap",
        "ppp",
        "dummy",
        "sit",
        "ip6tnl",
        "epdg",
        "ims",
        "lo"
    )

    fun generatePin(): String = String.format(Locale.US, "%04d", secureRandom.nextInt(10_000))

    /**
     * Strictly returns ONLY 192.168.x.x IPv4 addresses belonging to local Hotspot / Wi-Fi LAN
     * interfaces. SIM card / mobile data interfaces (rmnet, ccmni, pdp, wwan, 10.x, 100.64.x)
     * are unconditionally excluded so the host socket never exposes or binds to cellular IP.
     */
    fun detectHost192Endpoints(): List<WifiDropLanEndpoint> {
        val result = mutableListOf<WifiDropLanEndpoint>()
        val seenIps = HashSet<String>()

        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue

                val ifaceName = nif.name.orEmpty().lowercase(Locale.US)
                if (ifaceName.isBlank()) continue
                if (blockedInterfaceMarkers.any { marker ->
                        ifaceName == marker || ifaceName.startsWith(marker) || ifaceName.contains("_$marker")
                    }
                ) {
                    continue
                }

                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) {
                        continue
                    }
                    val ip = addr.hostAddress ?: continue

                    // Enforce strict 192.168.x.x local LAN/Hotspot subnet only (never SIM card IP)
                    if (!ip.startsWith("192.168.")) continue
                    if (!seenIps.add(ip)) continue

                    val isHotspot = ifaceName.contains("ap") ||
                        ifaceName.contains("swlan") ||
                        ifaceName.contains("softap") ||
                        ifaceName.contains("wlan1") ||
                        ifaceName.contains("wlan2") ||
                        ip.startsWith("192.168.43.") ||
                        ip.startsWith("192.168.137.") ||
                        ip.startsWith("192.168.49.") ||
                        ip.startsWith("192.168.225.") ||
                        ip.endsWith(".1")

                    result.add(
                        WifiDropLanEndpoint(
                            interfaceName = nif.name,
                            ipAddress = ip,
                            isHotspot = isHotspot
                        )
                    )
                }
            }
        }

        return result.sortedWith(
            compareByDescending<WifiDropLanEndpoint> { it.isHotspot }
                .thenByDescending { it.ipAddress.startsWith("192.168.43.") }
                .thenByDescending { it.interfaceName.lowercase(Locale.US).startsWith("wlan") }
                .thenBy { it.ipAddress }
        )
    }

    fun inspectUri(context: Context, uri: Uri): WifiDropSharedFile {
        var name = "OmniKitMY_${System.currentTimeMillis()}"
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val mime = context.contentResolver.getType(uri)
            ?: if (name.endsWith(".apk", ignoreCase = true)) {
                "application/vnd.android.package-archive"
            } else {
                "application/octet-stream"
            }

        return WifiDropSharedFile(
            uri = uri,
            displayName = name,
            sizeBytes = size,
            mimeType = mime
        )
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 0L -> "--"
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%.2f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
