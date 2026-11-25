package com.kefi.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object StreamServer {

    data class RegisteredTrack(
        val uri: String,
        val mimeType: String,
        val size: Long,
    )

    private const val TAG = "KefiStreamServer"
    private const val BUFFER_SIZE = 65_536
    private const val SOCKET_READ_TIMEOUT_MS = 15_000

    private val tracks = ConcurrentHashMap<String, RegisteredTrack>()
    private val lock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var serverScope: CoroutineScope? = null

    @Volatile
    private var port: Int = 0

    @Volatile
    private var token: String = ""

    @Volatile
    private var appContext: Context? = null

    fun start(context: Context): Int {
        synchronized(lock) {
            appContext = context.applicationContext
            val existing = serverSocket
            if (existing != null && !existing.isClosed && port > 0 && token.isNotEmpty()) {
                return port
            }
            val socket = ServerSocket(0).apply {
                reuseAddress = true
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            serverSocket = socket
            serverScope = scope
            port = socket.localPort
            token = UUID.randomUUID().toString()
            scope.launch {
                acceptLoop(socket, scope)
            }
            return port
        }
    }

    fun stop() {
        synchronized(lock) {
            runCatching { serverSocket?.close() }
            serverSocket = null
            runCatching { serverScope?.cancel() }
            serverScope = null
            port = 0
            token = ""
            tracks.clear()
        }
    }

    fun isRunning(): Boolean {
        val socket = serverSocket
        return socket != null && !socket.isClosed && port > 0 && token.isNotEmpty()
    }

    fun currentPort(): Int = port

    fun currentToken(): String = token

    fun register(
        context: Context,
        uri: String,
        mimeType: String? = null,
        size: Long? = null,
    ): String {
        appContext = context.applicationContext
        val id = UUID.randomUUID().toString()
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() }
            ?: runCatching { context.contentResolver.getType(Uri.parse(uri)) }.getOrNull()
            ?: "audio/mpeg"
        val resolvedSize = size ?: -1L
        tracks[id] = RegisteredTrack(uri = uri, mimeType = resolvedMime, size = resolvedSize)
        return id
    }

    fun register(id: String, track: RegisteredTrack) {
        tracks[id] = track
    }

    fun unregister(id: String) {
        tracks.remove(id)
    }

    fun clearTracks() {
        tracks.clear()
    }

    fun urlFor(context: Context, id: String): String? {
        val currentPort = start(context)
        val currentToken = token
        if (currentPort <= 0 || currentToken.isEmpty()) return null
        val ip = localIpv4Address(context) ?: return null
        return "http://$ip:$currentPort/stream/$currentToken/$id"
    }

    fun localIpv4Address(context: Context): String? {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            val candidates = ArrayList<Network>()
            cm.activeNetwork?.let { candidates.add(it) }
            @Suppress("DEPRECATION")
            for (network in cm.allNetworks) {
                if (!candidates.contains(network)) candidates.add(network)
            }
            var fallbackWifiIp: String? = null
            for (network in candidates) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                val linkProps = cm.getLinkProperties(network) ?: continue
                for (linkAddr in linkProps.linkAddresses) {
                    val addr = linkAddr.address as? Inet4Address ?: continue
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (isPrivateLanIpv4(addr)) return host
                    if (fallbackWifiIp == null) fallbackWifiIp = host
                }
            }
            if (fallbackWifiIp != null) return fallbackWifiIp
        }

        return runCatching {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            var siteLocalFallback: String? = null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                for (addr in Collections.list(iface.inetAddresses)) {
                    if (addr !is Inet4Address) continue
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    if (!addr.isSiteLocalAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (isPrivateLanIpv4(addr)) return@runCatching host
                    if (siteLocalFallback == null) siteLocalFallback = host
                }
            }
            siteLocalFallback
        }.getOrNull()
    }

    private fun isPrivateLanIpv4(addr: InetAddress): Boolean {
        val bytes = addr.address
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return (b0 == 192 && b1 == 168) ||
            (b0 == 10) ||
            (b0 == 172 && b1 in 16..31)
    }

    private fun acceptLoop(socket: ServerSocket, scope: CoroutineScope) {
        while (scope.isActive && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: SocketException) {
                break
            } catch (t: Throwable) {
                Log.w(TAG, "accept error", t)
                break
            }
            scope.launch {
                handleClient(client)
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = SOCKET_READ_TIMEOUT_MS
                val input = BufferedInputStream(socket.getInputStream())
                val out = BufferedOutputStream(socket.getOutputStream(), BUFFER_SIZE)

                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeSimpleResponse(out, 400, "Bad Request")
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1]

                val headers = HashMap<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.US)
                        val value = line.substring(colon + 1).trim()
                        headers[name] = value
                    }
                }

                if (method != "GET" && method != "HEAD") {
                    writeError(
                        out,
                        405,
                        "Method Not Allowed",
                        listOf("Allow: GET, HEAD"),
                    )
                    return
                }

                val path = rawTarget.substringBefore('?')
                if (!path.startsWith("/stream/")) {
                    writeSimpleResponse(out, 404, "Not Found")
                    return
                }
                val rest = path.removePrefix("/stream/")
                val slash = rest.indexOf('/')
                if (slash <= 0) {
                    writeSimpleResponse(out, 404, "Not Found")
                    return
                }
                val reqToken = rest.substring(0, slash)
                val id = rest.substring(slash + 1)

                val expectedToken = token
                if (expectedToken.isEmpty() || reqToken != expectedToken) {
                    writeSimpleResponse(out, 403, "Forbidden")
                    return
                }

                val track = tracks[id]
                val ctx = appContext
                if (track == null || ctx == null) {
                    writeSimpleResponse(out, 404, "Not Found")
                    return
                }

                val parsedUri = Uri.parse(track.uri)
                val afd = try {
                    ctx.contentResolver.openAssetFileDescriptor(parsedUri, "r")
                } catch (_: Throwable) {
                    null
                }
                if (afd == null) {
                    writeSimpleResponse(out, 404, "Not Found")
                    return
                }

                afd.use { descriptor ->
                    val totalSize = when {
                        track.size > 0L -> track.size
                        descriptor.length >= 0L -> descriptor.length
                        descriptor.parcelFileDescriptor.statSize >= 0L -> descriptor.parcelFileDescriptor.statSize
                        else -> -1L
                    }
                    val mime = track.mimeType.ifBlank {
                        ctx.contentResolver.getType(parsedUri) ?: "audio/mpeg"
                    }

                    val rangeHeader = headers["range"]
                    if (rangeHeader != null && totalSize > 0L) {
                        val range = parseRange(rangeHeader, totalSize)
                        if (range == null) {
                            writeError(
                                out,
                                416,
                                "Range Not Satisfiable",
                                listOf("Content-Range: bytes */$totalSize"),
                            )
                            return
                        }
                        val (start, end) = range
                        val contentLength = end - start + 1L
                        writeHeaders(
                            out = out,
                            statusCode = 206,
                            statusText = "Partial Content",
                            headers = listOf(
                                "Content-Type: $mime",
                                "Content-Length: $contentLength",
                                "Content-Range: bytes $start-$end/$totalSize",
                                "Accept-Ranges: bytes",
                                "Connection: close",
                            ),
                        )
                        if (method == "GET") {
                            descriptor.createInputStream().use { stream ->
                                seekStream(stream, descriptor.startOffset, start)
                                copyBounded(stream, out, contentLength)
                            }
                        }
                        out.flush()
                    } else {
                        val headerLines = mutableListOf(
                            "Content-Type: $mime",
                            "Accept-Ranges: bytes",
                            "Connection: close",
                        )
                        if (totalSize >= 0L) {
                            headerLines.add(1, "Content-Length: $totalSize")
                        }
                        writeHeaders(
                            out = out,
                            statusCode = 200,
                            statusText = "OK",
                            headers = headerLines,
                        )
                        if (method == "GET") {
                            descriptor.createInputStream().use { stream ->
                                if (totalSize >= 0L) {
                                    copyBounded(stream, out, totalSize)
                                } else {
                                    copyUnbounded(stream, out)
                                }
                            }
                        }
                        out.flush()
                    }
                }
            } catch (_: EOFException) {
            } catch (_: SocketException) {
            } catch (t: Throwable) {
                Log.w(TAG, "client error", t)
            }
        }
    }

    private fun parseRange(header: String, totalSize: Long): Pair<Long, Long>? {
        val trimmed = header.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return null
        val spec = trimmed.substring(6).trim()
        if (spec.isEmpty() || spec.contains(',')) return null
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        return if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = maxOf(0L, totalSize - suffix)
            start to (totalSize - 1L)
        } else {
            val start = startPart.toLongOrNull() ?: return null
            if (start < 0L || start >= totalSize) return null
            val end = if (endPart.isEmpty()) {
                totalSize - 1L
            } else {
                val parsedEnd = endPart.toLongOrNull() ?: return null
                minOf(parsedEnd, totalSize - 1L)
            }
            if (end < start) return null
            start to end
        }
    }

    private fun seekStream(stream: java.io.FileInputStream, baseOffset: Long, start: Long) {
        if (start <= 0L) return
        try {
            stream.channel.position(baseOffset + start)
        } catch (_: Throwable) {
            var remaining = start
            val skipBuf = ByteArray(8192)
            while (remaining > 0L) {
                val toRead = minOf(skipBuf.size.toLong(), remaining).toInt()
                val n = stream.read(skipBuf, 0, toRead)
                if (n <= 0) break
                remaining -= n
            }
        }
    }

    private fun copyBounded(
        input: java.io.InputStream,
        output: OutputStream,
        length: Long,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun copyUnbounded(input: java.io.InputStream, output: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) return null
        }
        return sb.toString()
    }

    private fun writeSimpleResponse(out: OutputStream, code: Int, text: String) {
        writeError(out, code, text, emptyList())
    }

    private fun writeError(
        out: OutputStream,
        code: Int,
        text: String,
        extraHeaders: List<String>,
    ) {
        val headers = ArrayList<String>(extraHeaders.size + 2)
        headers.addAll(extraHeaders)
        headers.add("Content-Length: 0")
        headers.add("Connection: close")
        writeHeaders(out, code, text, headers)
        out.flush()
    }

    private fun writeHeaders(
        out: OutputStream,
        statusCode: Int,
        statusText: String,
        headers: List<String>,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
        for (h in headers) {
            sb.append(h).append("\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
    }
}
