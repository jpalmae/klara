package com.klara.guia

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Tiny HTTP server that receives the photo the glasses upload (multipart/form-data with
 * `photo` + `requestId` fields) and hands the JPEG bytes to [onPhoto].
 */
class PhotoReceiver(private val onPhoto: (requestId: String?, jpeg: ByteArray) -> Unit) : AutoCloseable {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    var running: Boolean = false
        private set

    fun start(ports: List<Int> = listOf(8787, 8788, 8789, 8790)): Int {
        stop()
        var lastErr: Exception? = null
        for (p in ports) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress("0.0.0.0", p))
                serverSocket = s
                port = s.localPort
                running = true
                Thread { acceptLoop(s) }.apply { isDaemon = true; start() }
                return s.localPort
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("No hay puerto libre para recibir fotos")
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    override fun close() = stop()

    private fun acceptLoop(server: ServerSocket) {
        while (running && !server.isClosed) {
            try {
                val client = server.accept()
                Thread { handle(client) }.apply { isDaemon = true; start() }
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val head = readHeaders(input)
            if (head.isEmpty()) {
                client.close()
                return
            }
            val lines = head.split("\r\n")
            val requestLine = lines.firstOrNull() ?: ""
            val method = requestLine.substringBefore(' ')
            val headers = lines.drop(1).mapNotNull { line ->
                val i = line.indexOf(':')
                if (i <= 0) null else line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim()
            }.toMap()

            if (method.equals("GET", ignoreCase = true)) {
                val body = "ok".toByteArray()
                output.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray() + body
                )
                output.flush()
                client.close()
                return
            }

            val contentType = headers["content-type"] ?: ""
            val boundary = contentType.substringAfter("boundary=", "").trim().trim('"')
            val contentLength = headers["content-length"]?.toIntOrNull() ?: -1
            val body = if (contentLength >= 0) readN(input, contentLength) else readAll(input)

            var requestId: String? = null
            var photo: ByteArray? = null
            if (boundary.isNotEmpty()) {
                for (part in splitMultipart(body, boundary)) {
                    val sep = indexOf(part, "\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1), 0)
                    if (sep < 0) continue
                    val partHead = String(part, 0, sep, StandardCharsets.ISO_8859_1)
                    val data = part.copyOfRange(sep + 4, part.size)
                    val name = Regex("name=\"([^\"]*)\"").find(partHead)?.groupValues?.get(1) ?: continue
                    when (name) {
                        "photo", "file" -> photo = data
                        "requestId" -> requestId = String(data, StandardCharsets.UTF_8).trim()
                    }
                }
            } else if (contentType.startsWith("image/")) {
                photo = body
            }

            if (photo != null && photo.isNotEmpty()) {
                onPhoto(requestId, photo)
            }

            val resp = "{\"ok\":true}".toByteArray()
            output.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${resp.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray() + resp
            )
            output.flush()
            client.close()
        } catch (_: Exception) {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readHeaders(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            out.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
            if (out.size() > 64 * 1024) break
        }
        return String(out.toByteArray(), StandardCharsets.ISO_8859_1).trimEnd('\r', '\n')
    }

    private fun readN(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(out, read, n - read)
            if (r < 0) break
            read += r
        }
        return if (read == n) out else out.copyOf(read)
    }

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        try {
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                out.write(buf, 0, r)
            }
        } catch (_: Exception) {
        }
        return out.toByteArray()
    }

    private fun splitMultipart(body: ByteArray, boundary: String): List<ByteArray> {
        val delim = "--$boundary".toByteArray(StandardCharsets.ISO_8859_1)
        val parts = ArrayList<ByteArray>()
        var pos = indexOf(body, delim, 0)
        while (pos >= 0) {
            var start = pos + delim.size
            if (start + 1 < body.size && body[start] == '-'.code.toByte() && body[start + 1] == '-'.code.toByte()) break
            if (start + 1 < body.size && body[start] == '\r'.code.toByte() && body[start + 1] == '\n'.code.toByte()) start += 2
            val next = indexOf(body, delim, start)
            var end = if (next < 0) body.size else next
            if (end >= 2 && body[end - 2] == '\r'.code.toByte() && body[end - 1] == '\n'.code.toByte()) end -= 2
            if (end > start) parts.add(body.copyOfRange(start, end))
            pos = next
        }
        return parts
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
        if (pattern.isEmpty()) return -1
        val last = data.size - pattern.size
        var i = from
        outer@ while (i <= last) {
            var j = 0
            while (j < pattern.size) {
                if (data[i + j] != pattern[j]) {
                    i++
                    continue@outer
                }
                j++
            }
            return i
        }
        return -1
    }
}
