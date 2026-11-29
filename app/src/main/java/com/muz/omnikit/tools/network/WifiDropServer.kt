package com.muz.omnikit.tools.network

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WifiDropServer(
    private val context: Context,
    private val onNotificationDirty: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val validSessions = ConcurrentHashMap.newKeySet<String>()
    private val failedPinAttempts = AtomicInteger(0)
    private val pinLockoutUntilMs = AtomicLong(0L)
    private val activeTransfersCount = AtomicInteger(0)
    private val lastActivityAtMs = AtomicLong(System.currentTimeMillis())

    @Volatile
    var boundEndpoint: WifiDropLanEndpoint? = null
        private set

    @Volatile
    var boundPort: Int = 0
        private set

    fun hasActiveTransfers(): Boolean = activeTransfersCount.get() > 0

    fun idleMillis(): Long = (System.currentTimeMillis() - lastActivityAtMs.get()).coerceAtLeast(0L)

    fun revokeAllSessions() {
        validSessions.clear()
        failedPinAttempts.set(0)
        pinLockoutUntilMs.set(0L)
        WifiDropStateHolder.update { it.copy(connectedSessionsCount = 0) }
    }

    /**
     * Binds ServerSocket strictly to the chosen 192.168.x.x local Hotspot / Wi-Fi LAN IP.
     * Never binds to 0.0.0.0 or any SIM card (rmnet/ccmni) interface.
     */
    fun start(preferredIp: String? = null): Result<Pair<WifiDropLanEndpoint, Int>> {
        stop()

        val endpoints = WifiDropNetworkUtils.detectHost192Endpoints()
        if (endpoints.isEmpty()) {
            return Result.failure(
                IllegalStateException("NO_192_LAN_IP")
            )
        }

        val target = endpoints.firstOrNull { it.ipAddress == preferredIp } ?: endpoints.first()
        val bindAddress = runCatching { InetAddress.getByName(target.ipAddress) }
            .getOrElse { return Result.failure(it) }

        val socket = bindStrictlyToAddress(bindAddress)
            .getOrElse { return Result.failure(it) }

        serverSocket = socket
        boundEndpoint = target
        boundPort = socket.localPort
        lastActivityAtMs.set(System.currentTimeMillis())

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                activeSockets.add(client)
                launch {
                    try {
                        handleClient(client)
                    } catch (_: Exception) {
                        // Client dropped or socket closed during shutdown
                    } finally {
                        activeSockets.remove(client)
                        runCatching { client.close() }
                    }
                }
            }
        }

        return Result.success(target to boundPort)
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeSockets.forEach { sock -> runCatching { sock.close() } }
        activeSockets.clear()
        validSessions.clear()
        failedPinAttempts.set(0)
        pinLockoutUntilMs.set(0L)
        activeTransfersCount.set(0)
        boundEndpoint = null
        boundPort = 0
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }

    private fun bindStrictlyToAddress(bindAddress: InetAddress): Result<ServerSocket> {
        val candidatePorts = (DEFAULT_PORT..(DEFAULT_PORT + 9)).toList() + listOf(0)
        var lastErr: Throwable? = null
        for (port in candidatePorts) {
            val attempt = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bindAddress, port), 32)
                }
            }
            if (attempt.isSuccess) return attempt
            lastErr = attempt.exceptionOrNull()
        }
        return Result.failure(lastErr ?: IllegalStateException("Unable to bind 192.168.x.x socket"))
    }

    private fun handleClient(client: Socket) {
        client.soTimeout = 60_000
        client.tcpNoDelay = true
        lastActivityAtMs.set(System.currentTimeMillis())

        val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
        val output = BufferedOutputStream(client.getOutputStream(), 64 * 1024)

        val requestLine = readAsciiLine(input) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return

        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val path = rawTarget.substringBefore('?')
        val queryString = rawTarget.substringAfter('?', "")

        val headers = HashMap<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase(Locale.US)
                val value = line.substring(idx + 1).trim()
                headers[key] = value
            }
        }

        // Handle HTTP 100-continue if browser/client requests it before streaming body
        if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            output.flush()
        }

        val state = WifiDropStateHolder.state.value
        val reqToken = extractAuthToken(headers, queryString)
        val isAuthenticated = !state.pinEnabled || (!reqToken.isNullOrBlank() && reqToken in validSessions)

        when {
            method == "GET" && (path == "/" || path == "/index.html") -> {
                val hostLabel = boundEndpoint?.let { "${it.ipAddress}:$boundPort" } ?: "192.168.x.x"
                val html = WifiDropWebUi.buildHtmlPage(hostLabel, state.pinEnabled)
                writeTextResponse(output, "200 OK", "text/html; charset=utf-8", html)
            }

            method == "GET" && path == "/api/status" -> {
                val json = """{"pinRequired":${state.pinEnabled},"authenticated":$isAuthenticated}"""
                writeTextResponse(output, "200 OK", "application/json; charset=utf-8", json)
            }

            method == "POST" && path == "/api/auth" -> {
                handleAuth(input, output, headers, state)
            }

            method == "POST" && path == "/api/logout" -> {
                if (!reqToken.isNullOrBlank()) {
                    validSessions.remove(reqToken)
                    WifiDropStateHolder.update { it.copy(connectedSessionsCount = validSessions.size) }
                }
                val extraHeaders = listOf("Set-Cookie: omnikit_sid=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict")
                writeTextResponse(output, "200 OK", "application/json; charset=utf-8", """{"ok":true}""", extraHeaders)
            }

            method == "GET" && path == "/api/files" -> {
                if (!isAuthenticated) {
                    writeTextResponse(output, "401 Unauthorized", "application/json; charset=utf-8", """{"error":"PIN required"}""")
                    return
                }
                val itemsJson = state.sharedFiles.joinToString(",") { f ->
                    """{"id":"${escapeJson(f.id)}","name":"${escapeJson(f.displayName)}","size":${f.sizeBytes},"downloads":${f.downloadCount}}"""
                }
                writeTextResponse(output, "200 OK", "application/json; charset=utf-8", """{"files":[$itemsJson]}""")
            }

            (method == "GET" || method == "HEAD") && path.startsWith("/api/download/") -> {
                if (!isAuthenticated) {
                    writeTextResponse(output, "401 Unauthorized", "text/plain; charset=utf-8", "Unauthorized")
                    return
                }
                val fileId = path.removePrefix("/api/download/").trim()
                handleDownload(method, fileId, output)
            }

            method == "POST" && path == "/api/upload" -> {
                if (!isAuthenticated) {
                    writeTextResponse(output, "401 Unauthorized", "application/json; charset=utf-8", """{"error":"Unauthorized"}""")
                    return
                }
                handleUpload(input, output, headers)
            }

            else -> {
                writeTextResponse(output, "404 Not Found", "text/plain; charset=utf-8", "Not Found")
            }
        }
    }

    private fun handleAuth(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
        state: WifiDropUiState
    ) {
        val now = System.currentTimeMillis()
        val lockoutEnd = pinLockoutUntilMs.get()
        if (now < lockoutEnd) {
            val waitSec = ((lockoutEnd - now) / 1000L).coerceAtLeast(1L)
            writeTextResponse(
                output,
                "429 Too Many Requests",
                "application/json; charset=utf-8",
                """{"ok":false,"error":"Terlalu banyak cubaan salah. Cuba lagi dalam ${waitSec}s."}"""
            )
            return
        }

        val length = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 64)
        val bodyBytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val r = input.read(bodyBytes, offset, length - offset)
            if (r == -1) break
            offset += r
        }
        val submittedPin = String(bodyBytes, 0, offset, StandardCharsets.UTF_8).trim()

        if (!state.pinEnabled || submittedPin == state.pinCode) {
            failedPinAttempts.set(0)
            val token = UUID.randomUUID().toString().replace("-", "")
            validSessions.add(token)
            WifiDropStateHolder.update { it.copy(connectedSessionsCount = validSessions.size) }
            val cookie = "Set-Cookie: omnikit_sid=$token; Path=/; HttpOnly; SameSite=Strict"
            writeTextResponse(
                output,
                "200 OK",
                "application/json; charset=utf-8",
                """{"ok":true,"token":"$token"}""",
                listOf(cookie)
            )
        } else {
            val fails = failedPinAttempts.incrementAndGet()
            if (fails >= 5) {
                pinLockoutUntilMs.set(System.currentTimeMillis() + 30_000L)
                failedPinAttempts.set(0)
            }
            writeTextResponse(
                output,
                "401 Unauthorized",
                "application/json; charset=utf-8",
                """{"ok":false,"error":"PIN tidak tepat. Sila semak skrin telefon."}"""
            )
        }
    }

    private fun handleDownload(method: String, fileId: String, output: BufferedOutputStream) {
        val item = WifiDropStateHolder.state.value.sharedFiles.firstOrNull { it.id == fileId }
        if (item == null) {
            writeTextResponse(output, "404 Not Found", "text/plain; charset=utf-8", "File not found")
            return
        }

        val asciiFallback = item.displayName
            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
            .ifBlank { "OmniKitMY_File" }
        val encodedUtf8 = URLEncoder.encode(item.displayName, StandardCharsets.UTF_8.name())
            .replace("+", "%20")

        val headerStr = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${item.mimeType}\r\n")
            if (item.sizeBytes > 0L) {
                append("Content-Length: ${item.sizeBytes}\r\n")
            }
            append("Content-Disposition: attachment; filename=\"$asciiFallback\"; filename*=UTF-8''$encodedUtf8\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headerStr.toByteArray(StandardCharsets.UTF_8))

        if (method == "HEAD") {
            output.flush()
            return
        }

        activeTransfersCount.incrementAndGet()
        try {
            context.contentResolver.openInputStream(item.uri)?.use { stream ->
                val buf = ByteArray(64 * 1024)
                var sent = 0L
                var lastReportMs = 0L
                while (true) {
                    val read = stream.read(buf)
                    if (read == -1) break
                    output.write(buf, 0, read)
                    sent += read
                    lastActivityAtMs.set(System.currentTimeMillis())

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 200L) {
                        lastReportMs = now
                        WifiDropStateHolder.update {
                            it.copy(
                                activeTransfer = ActiveTransferProgress(
                                    direction = TransferDirection.DOWNLOAD_TO_PC,
                                    fileName = item.displayName,
                                    transferredBytes = sent,
                                    totalBytes = item.sizeBytes
                                )
                            )
                        }
                        onNotificationDirty()
                    }
                }
                output.flush()
                WifiDropStateHolder.incrementSharedDownloadCount(item.id)
            }
        } finally {
            activeTransfersCount.decrementAndGet()
            WifiDropStateHolder.update { it.copy(activeTransfer = null) }
            onNotificationDirty()
        }
    }

    private fun handleUpload(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        if (contentLength < 0L) {
            writeTextResponse(
                output,
                "411 Length Required",
                "application/json; charset=utf-8",
                """{"error":"Content-Length required"}"""
            )
            return
        }

        val rawNameHeader = headers["x-file-name"].orEmpty()
        val decodedName = runCatching {
            URLDecoder.decode(rawNameHeader, StandardCharsets.UTF_8.name())
        }.getOrDefault(rawNameHeader)
        val safeFileName = sanitizeFileName(decodedName)

        val mimeHeader = headers["x-file-mime"]?.substringBefore(';')?.trim().orEmpty()
        val mimeType = if (mimeHeader.isNotBlank() && mimeHeader != "application/octet-stream") {
            mimeHeader
        } else {
            guessMimeType(safeFileName)
        }

        activeTransfersCount.incrementAndGet()
        var pendingUri: Uri? = null
        var legacyTempFile: File? = null
        var completedOk = false
        var bytesWritten = 0L

        try {
            val outPair: Pair<Uri, java.io.OutputStream> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeFileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/OmniKitMY")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert failed")
                pendingUri = uri
                val os = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("MediaStore openOutputStream failed")
                uri to os
            } else {
                val dir = File(
                    context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                    "OmniKitMY"
                ).apply { mkdirs() }
                val dest = resolveUniqueLegacyFile(dir, safeFileName)
                legacyTempFile = dest
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
                uri to FileOutputStream(dest)
            }

            val savedUri = outPair.first
            outPair.second.use { fileOut ->
                val buf = ByteArray(64 * 1024)
                var remaining = contentLength
                var lastReportMs = 0L

                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val r = input.read(buf, 0, toRead)
                    if (r == -1) break
                    fileOut.write(buf, 0, r)
                    bytesWritten += r
                    remaining -= r
                    lastActivityAtMs.set(System.currentTimeMillis())

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 180L || remaining == 0L) {
                        lastReportMs = now
                        WifiDropStateHolder.update {
                            it.copy(
                                activeTransfer = ActiveTransferProgress(
                                    direction = TransferDirection.UPLOAD_TO_PHONE,
                                    fileName = safeFileName,
                                    transferredBytes = bytesWritten,
                                    totalBytes = contentLength
                                )
                            )
                        }
                        onNotificationDirty()
                    }
                }
                fileOut.flush()
            }

            if (bytesWritten < contentLength) {
                throw IllegalStateException("Incomplete upload ($bytesWritten / $contentLength)")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pendingUri?.let { uri ->
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, doneValues, null, null)
                }
            }

            completedOk = true
            WifiDropStateHolder.addReceivedFile(
                WifiDropReceivedFile(
                    displayName = safeFileName,
                    sizeBytes = bytesWritten,
                    mimeType = mimeType,
                    savedUri = savedUri
                )
            )
            writeTextResponse(
                output,
                "200 OK",
                "application/json; charset=utf-8",
                """{"ok":true,"name":"${escapeJson(safeFileName)}","size":$bytesWritten}"""
            )
        } catch (e: Exception) {
            // Clean up any partial file so Downloads/OmniKitMY stays spotless
            if (!completedOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    pendingUri?.let { uri ->
                        runCatching { context.contentResolver.delete(uri, null, null) }
                    }
                }
                legacyTempFile?.let { runCatching { it.delete() } }
            }
            runCatching {
                writeTextResponse(
                    output,
                    "500 Internal Server Error",
                    "application/json; charset=utf-8",
                    """{"ok":false,"error":"${escapeJson(e.localizedMessage ?: "Upload failed")}"}"""
                )
            }
        } finally {
            activeTransfersCount.decrementAndGet()
            WifiDropStateHolder.update { it.copy(activeTransfer = null) }
            onNotificationDirty()
        }
    }

    private fun extractAuthToken(headers: Map<String, String>, queryString: String): String? {
        headers["x-auth-token"]?.takeIf { it.isNotBlank() }?.let { return it }

        if (queryString.isNotBlank()) {
            queryString.split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0 && pair.substring(0, eq) == "token") {
                    val value = runCatching {
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
                    }.getOrDefault(pair.substring(eq + 1))
                    if (value.isNotBlank()) return value
                }
            }
        }

        val cookieHeader = headers["cookie"].orEmpty()
        if (cookieHeader.isNotBlank()) {
            cookieHeader.split(';').forEach { part ->
                val trimmed = part.trim()
                if (trimmed.startsWith("omnikit_sid=")) {
                    val value = trimmed.removePrefix("omnikit_sid=").trim()
                    if (value.isNotBlank()) return value
                }
            }
        }
        return null
    }

    private fun writeTextResponse(
        out: BufferedOutputStream,
        status: String,
        contentType: String,
        body: String,
        extraHeaders: List<String> = emptyList()
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder().apply {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            extraHeaders.forEach { append(it).append("\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var any = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (any) baos.toString(StandardCharsets.UTF_8.name()) else null
            }
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 16 * 1024) break
        }
        return baos.toString(StandardCharsets.UTF_8.name())
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\x00-\\x1F<>:\"|?*]"), "_")
            .replace("..", "_")
            .trim()
            .take(180)
        return base.ifBlank { "OmniKitMY_File_${System.currentTimeMillis()}.bin" }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext == "apk") return "application/vnd.android.package-archive"
        if (ext.isBlank()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun resolveUniqueLegacyFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$counter$ext")
            counter++
        }
        return candidate
    }

    private fun escapeJson(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append(' ') else sb.append(ch)
            }
        }
        return sb.toString()
    }

    companion object {
        const val DEFAULT_PORT = 8766
    }
}
