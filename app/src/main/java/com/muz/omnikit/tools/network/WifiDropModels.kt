package com.muz.omnikit.tools.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

    fun refreshEndpoints(context: Context) {
        val detected = WifiDropNetworkUtils.detectHostLanEndpoints(context)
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

    // Cellular (SIM card), VPN, and tunnel interfaces that must NEVER be used to host Wi-Fi Drop
    private val blockedInterfaceMarkers = listOf(
        "rmnet",
        "ccmni",
        "seth",
        "pdp",
        "wwan",
        "clat",
        "v4-",
        "tun",
        "tap",
        "ppp",
        "dummy",
        "sit",
        "ip6tnl",
        "epdg",
        "ims",
        "lo",
        "radio",
        "cell",
        "ril",
        "mbim",
        "qmi"
    )

    // Strict whitelist of local Hotspot / Wi-Fi / LAN / USB tethering interface prefixes
    private val allowedLanPrefixes = listOf(
        "ap",
        "softap",
        "swlan",
        "wlan",
        "wifi",
        "p2p",
        "br",
        "tether",
        "rndis",
        "eth",
        "en",
        "wl"
    )

    fun generatePin(): String = String.format(Locale.US, "%04d", secureRandom.nextInt(10_000))

    /**
     * Detects private RFC1918 IPv4 addresses (192.168.x.x, 10.x.x.x, 172.16-31.x.x) belonging
     * strictly to local Hotspot / Wi-Fi LAN interfaces.
     *
     * Android 12/13+ (including Realme UI) uses PrivateAddressCoordinator which often assigns
     * randomized 10.x.x.x or 172.16-31.x.x subnets to Personal Hotspot instead of 192.168.43.x.
     *
     * SIM card / mobile data and VPN interfaces are blocked via two independent layers:
     * 1) Active ConnectivityManager TRANSPORT_CELLULAR / TRANSPORT_VPN IP & interface exclusion
     * 2) Strict local Hotspot/Wi-Fi interface whitelist + cellular marker blacklist
     */
    fun detectHostLanEndpoints(context: Context): List<WifiDropLanEndpoint> {
        val blockedIps = HashSet<String>()
        val blockedIfaces = HashSet<String>()
        val wifiClientIps = HashSet<String>()
        val wifiClientIfaces = HashSet<String>()

        // Layer 1: Query ConnectivityManager to explicitly blacklist all active SIM/VPN IPs & interfaces
        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            @Suppress("DEPRECATION")
            val networks = cm?.allNetworks.orEmpty()
            for (net in networks) {
                runCatching {
                    val caps = cm?.getNetworkCapabilities(net) ?: return@runCatching
                    val lp = cm.getLinkProperties(net) ?: return@runCatching
                    val iface = lp.interfaceName?.lowercase(Locale.US).orEmpty()
                    val isCellularOrVpn = (
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        ) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

                    if (isCellularOrVpn) {
                        if (iface.isNotBlank()) blockedIfaces.add(iface)
                        lp.linkAddresses.forEach { la ->
                            la.address?.hostAddress?.let { blockedIps.add(it) }
                        }
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        if (iface.isNotBlank()) wifiClientIfaces.add(iface)
                        lp.linkAddresses.forEach { la ->
                            la.address?.hostAddress?.let { wifiClientIps.add(it) }
                        }
                    }
                }
            }
        }

        val result = mutableListOf<WifiDropLanEndpoint>()
        val seenIps = HashSet<String>()

        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = runCatching { interfaces.nextElement() }.getOrNull() ?: continue
                // Isolate each interface in runCatching so one restricted Android interface never aborts the scan
                runCatching {
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) return@runCatching

                    val rawName = nif.name.orEmpty()
                    val ifaceName = rawName.lowercase(Locale.US)
                    if (ifaceName.isBlank()) return@runCatching

                    if (ifaceName in blockedIfaces) return@runCatching
                    if (blockedInterfaceMarkers.any { marker ->
                            ifaceName == marker ||
                                ifaceName.startsWith(marker) ||
                                ifaceName.contains("_$marker") ||
                                ifaceName.contains("-$marker")
                        }
                    ) {
                        return@runCatching
                    }

                    // Only accept known local Hotspot / Wi-Fi / LAN interface names
                    if (allowedLanPrefixes.none { prefix -> ifaceName.startsWith(prefix) }) {
                        return@runCatching
                    }

                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr !is Inet4Address ||
                            addr.isLoopbackAddress ||
                            addr.isLinkLocalAddress ||
                            !addr.isSiteLocalAddress
                        ) {
                            continue
                        }

                        val ip = addr.hostAddress ?: continue
                        if (ip in blockedIps) continue
                        if (!seenIps.add(ip)) continue

                        val isHotspot = ifaceName.startsWith("ap") ||
                            ifaceName.startsWith("softap") ||
                            ifaceName.startsWith("swlan") ||
                            ifaceName.startsWith("tether") ||
                            ifaceName.startsWith("br") ||
                            ifaceName == "wlan1" ||
                            ifaceName == "wlan2" ||
                            (ifaceName.startsWith("wlan") && ip !in wifiClientIps && ifaceName !in wifiClientIfaces) ||
                            ip.startsWith("192.168.43.") ||
                            ip.startsWith("192.168.137.") ||
                            ip.startsWith("192.168.49.") ||
                            ip.startsWith("192.168.225.")

                        result.add(
                            WifiDropLanEndpoint(
                                interfaceName = rawName,
                                ipAddress = ip,
                                isHotspot = isHotspot
                            )
                        )
                    }
                }
            }
        }

        return result.sortedWith(
            compareByDescending<WifiDropLanEndpoint> { it.isHotspot }
                .thenByDescending {
                    val lower = it.interfaceName.lowercase(Locale.US)
                    lower.startsWith("ap") || lower.startsWith("softap") || lower.startsWith("swlan") || lower.startsWith("wlan")
                }
                .thenByDescending { it.ipAddress.startsWith("192.168.") }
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
