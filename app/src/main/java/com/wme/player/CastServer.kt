package com.wme.player

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Tiny HTTP server for casting. A Chromecast cannot read files on the phone, so while
 * casting we serve the registered videos (with Range support for seeking) and subtitles
 * (converted to WebVTT) on the local Wi-Fi. Every link has a random secret, and only
 * registered files are served.
 */
object CastServer {

    private class Entry(val uri: Uri, val mime: String, val subtitle: Boolean)

    private val random = SecureRandom()
    private val entries = ConcurrentHashMap<String, Entry>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "wme-cast").apply { isDaemon = true } }

    @Volatile private var server: ServerSocket? = null
    @Volatile private var secret = ""
    private lateinit var appContext: Context

    /** Starts the server if needed. Returns the base URL, or null when the phone has no Wi-Fi address. */
    @Synchronized
    fun start(context: Context): String? {
        appContext = context.applicationContext
        val ip = localIp() ?: return null
        val s = server ?: ServerSocket(0).also { socket ->
            server = socket
            secret = randomId(16)
            pool.execute { acceptLoop(socket) }
        }
        return "http://$ip:${s.localPort}/$secret"
    }

    /** Makes a file available. Returns its path, to add after the base URL. */
    fun register(uri: Uri, mime: String, subtitle: Boolean = false): String {
        val id = randomId(8)
        entries[id] = Entry(uri, mime, subtitle)
        return "/$id"
    }

    @Synchronized
    fun stop() {
        try {
            server?.close()
        } catch (_: IOException) {
        }
        server = null
        entries.clear()
    }

    private fun randomId(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** The phone's Wi-Fi (or hotspot) IPv4 address. */
    private fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan") }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 30_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                val requestLine = reader.readLine() ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val parts = requestLine.split(' ')
                val method = parts.getOrNull(0) ?: ""
                val path = parts.getOrNull(1)?.substringBefore('?') ?: ""
                val out = sock.getOutputStream()

                if (method == "OPTIONS") {
                    writeHead(out, "204 No Content", "text/plain", 0, emptyMap())
                    return
                }
                val segs = path.trim('/').split('/')
                val entry = if (segs.size == 2 && segs[0] == secret) entries[segs[1]] else null
                if (entry == null || (method != "GET" && method != "HEAD")) {
                    writeHead(out, "404 Not Found", "text/plain", 0, emptyMap())
                    return
                }
                if (entry.subtitle) serveSubtitle(out, entry, method == "HEAD")
                else serveVideo(out, entry, headers["range"], method == "HEAD")
            } catch (_: IOException) {
                // The TV often closes a connection early (for example when seeking). That is normal.
            } catch (_: Exception) {
            }
        }
    }

    private fun serveVideo(out: OutputStream, e: Entry, range: String?, headOnly: Boolean) {
        val pfd = appContext.contentResolver.openFileDescriptor(e.uri, "r") ?: throw IOException("cannot open")
        pfd.use {
            val size = it.statSize
            var start = 0L
            var end = size - 1
            var partial = false
            if (range != null && range.startsWith("bytes=") && size > 0) {
                val spec = range.removePrefix("bytes=").substringBefore(',')
                val a = spec.substringBefore('-').trim()
                val b = spec.substringAfter('-').trim()
                if (a.isEmpty()) {
                    start = (size - (b.toLongOrNull() ?: 0L)).coerceAtLeast(0) // last N bytes
                } else {
                    start = a.toLongOrNull() ?: 0L
                    if (b.isNotEmpty()) end = (b.toLongOrNull() ?: end).coerceAtMost(size - 1)
                }
                if (start >= size) {
                    writeHead(out, "416 Range Not Satisfiable", e.mime, 0, mapOf("Content-Range" to "bytes */$size"))
                    return
                }
                partial = true
            }
            val length = end - start + 1
            val extra = mutableMapOf("Accept-Ranges" to "bytes")
            if (partial) extra["Content-Range"] = "bytes $start-$end/$size"
            writeHead(out, if (partial) "206 Partial Content" else "200 OK", e.mime, length, extra)
            if (headOnly) return
            FileInputStream(it.fileDescriptor).use { input ->
                input.channel.position(start)
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    out.write(buf, 0, n)
                    left -= n
                }
                out.flush()
            }
        }
    }

    private fun serveSubtitle(out: OutputStream, e: Entry, headOnly: Boolean) {
        val text = appContext.contentResolver.openInputStream(e.uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw IOException("cannot open")
        val vtt = toVtt(text).toByteArray(Charsets.UTF_8)
        writeHead(out, "200 OK", "text/vtt; charset=utf-8", vtt.size.toLong(), emptyMap())
        if (!headOnly) {
            out.write(vtt)
            out.flush()
        }
    }

    /** SRT -> WebVTT: add the header and use '.' for milliseconds. VTT passes through. */
    fun toVtt(text: String): String {
        val clean = text.removePrefix("\uFEFF").replace("\r\n", "\n")
        if (clean.trimStart().startsWith("WEBVTT")) return clean
        val time = Regex("(\\d{1,2}:\\d{2}:\\d{2}),(\\d{3})")
        return "WEBVTT\n\n" + clean.lines().joinToString("\n") { line ->
            if ("-->" in line) time.replace(line) { m -> "${m.groupValues[1]}.${m.groupValues[2]}" } else line
        }
    }

    private fun writeHead(out: OutputStream, status: String, mime: String, length: Long, extra: Map<String, String>) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        sb.append("Content-Type: ").append(mime).append("\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        // The Cast receiver is a web page, so it needs CORS headers (for subtitles especially).
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Headers: Content-Type, Range\r\n")
        sb.append("Access-Control-Expose-Headers: Content-Range, Content-Length, Accept-Ranges\r\n")
        extra.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }
}
