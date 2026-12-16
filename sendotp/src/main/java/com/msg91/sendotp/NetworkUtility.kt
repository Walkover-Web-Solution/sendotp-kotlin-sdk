package com.msg91.sendotp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLException

/**
 * HTTP helper for OTP APIs.
 *
 * Redirect policy matches MSG91 React Native RawFetch:
 * - Follow vendor/SNA redirect chains (third-party vendors, carriers, etc.)
 * - No public host allowlist on redirects (backends use multiple vendors),
 *   but local/private IP redirect targets are blocked
 * - Allow HTTPS and HTTP (SNA often needs HTTPS → HTTP)
 * - HTTP uses a raw socket so Android cleartext rules do not block carrier hops
 */
object NetworkUtils {
    private const val MAX_REDIRECTS = 10
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 1_048_576 // 1 MB
    private val ASCII: Charset = StandardCharsets.US_ASCII
    private val UTF8: Charset = StandardCharsets.UTF_8
    private val LATIN1: Charset = Charset.forName("ISO-8859-1")

    @Throws(IOException::class)
    fun post(urlString: String, jsonBody: String, redirectCount: Int = 0): String {
        return executeRequest {
            ensureRedirectBudget(redirectCount)
            val url = parseHttpUrl(urlString)

            val connection = url.openConnection() as HttpURLConnection
            try {
                applyTimeouts(connection)
                connection.instanceFollowRedirects = false
                connection.requestMethod = "POST"
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                connection.doOutput = true
                connection.doInput = true

                // Closing the request body stream is correct for HttpURLConnection.
                OutputStreamWriter(connection.outputStream, UTF8).use { writer ->
                    writer.write(jsonBody)
                }

                handleHttpUrlConnectionResponse(connection, redirectCount)
            } finally {
                connection.disconnect()
            }
        }
    }

    @Throws(IOException::class)
    fun get(urlString: String, redirectCount: Int = 0): String {
        return get(urlString, emptyMap(), redirectCount)
    }

    @Throws(IOException::class)
    fun get(urlString: String, headers: Map<String, String>, redirectCount: Int = 0): String {
        return executeRequest {
            ensureRedirectBudget(redirectCount)
            val url = parseHttpUrl(urlString)

            if (url.protocol.equals("http", ignoreCase = true)) {
                performHttpSocketGet(url, redirectCount, headers)
            } else {
                performHttpsGet(url, redirectCount, headers)
            }
        }
    }

    @Throws(IOException::class)
    private fun performHttpsGet(url: URL, redirectCount: Int, headers: Map<String, String>): String {
        val connection = url.openConnection() as HttpURLConnection
        try {
            applyTimeouts(connection)
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            connection.doInput = true
            applyHeaders(connection, headers)

            return handleHttpUrlConnectionResponse(connection, redirectCount)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Plain HTTP via raw socket — same approach as RN RawFetch, so SNA/carrier
     * cleartext redirects are not blocked by Android Network Security Config.
     */
    @Throws(IOException::class)
    private fun performHttpSocketGet(
        url: URL,
        redirectCount: Int,
        headers: Map<String, String>
    ): String {
        val host = url.host ?: throw IOException("Missing host in URL")
        val port = if (url.port > 0) url.port else 80
        var path = if (url.path.isNullOrEmpty()) "/" else url.path
        if (url.query != null) {
            path += "?${url.query}"
        }

        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(host).append("\r\n")
            append("Connection: close\r\n")
            append("Accept: */*\r\n")
            append("User-Agent: msg91-sendotp-android/1.1.0\r\n")
            headers.forEach { (key, value) ->
                if (isSafeHeader(key, value)) {
                    append(key).append(": ").append(value).append("\r\n")
                }
            }
            append("\r\n")
        }

        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS

            // Never close these streams before the socket — closing either can close the socket.
            val os = socket.getOutputStream()
            os.write(request.toByteArray(ASCII))
            os.flush()

            val raw = readBoundedBytes(socket.getInputStream(), closeStream = false)
            val headerBodySep = "\r\n\r\n".toByteArray(ASCII)
            val sepIdx = indexOf(raw, headerBodySep)
            if (sepIdx < 0) {
                throw IOException("Invalid HTTP response from $host (no headers)")
            }

            val headerBlock = String(raw, 0, sepIdx, LATIN1)
            val lines = headerBlock.split("\r\n")
            if (lines.isEmpty()) {
                throw IOException("Empty HTTP response from $host")
            }

            val statusParts = lines[0].split(" ", limit = 3)
            if (statusParts.size < 2) {
                throw IOException("Bad HTTP status line from $host: ${lines[0]}")
            }
            val statusCode = statusParts[1].toIntOrNull()
                ?: throw IOException("Bad HTTP status code from $host: ${lines[0]}")

            val responseHeaders = LinkedHashMap<String, String>()
            for (i in 1 until lines.size) {
                val colon = lines[i].indexOf(':')
                if (colon < 0) continue
                val key = lines[i].substring(0, colon).trim().lowercase()
                val value = lines[i].substring(colon + 1).trim()
                responseHeaders[key] = value
            }

            val location = responseHeaders["location"]
            if (statusCode in 300..399 && !location.isNullOrEmpty()) {
                return get(resolveUrl(url, location), redirectCount + 1)
            }

            var bodyBytes = raw.copyOfRange(sepIdx + headerBodySep.size, raw.size)
            val transferEncoding = responseHeaders["transfer-encoding"]
            if (transferEncoding != null && transferEncoding.contains("chunked", ignoreCase = true)) {
                bodyBytes = decodeChunked(bodyBytes)
            }

            val body = String(bodyBytes, UTF8)
            return normalizeResponseBody(body, statusCode, url.toString())
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    @Throws(IOException::class)
    private fun handleHttpUrlConnectionResponse(
        connection: HttpURLConnection,
        redirectCount: Int
    ): String {
        val responseCode = try {
            connection.responseCode
        } catch (e: IOException) {
            throw IOException("Failed to read HTTP response: ${e.message}", e)
        }

        val redirectUrl = connection.getHeaderField("Location")
        if (responseCode in 300..399 && !redirectUrl.isNullOrEmpty()) {
            val resolvedRedirect = resolveUrl(connection.url, redirectUrl)
            return get(resolvedRedirect, redirectCount + 1)
        }

        val inputStream = try {
            if (responseCode in 200..399) {
                connection.inputStream
            } else {
                connection.errorStream
            }
        } catch (e: IOException) {
            // Some Android versions throw when the body is empty.
            null
        }

        val body = if (inputStream != null) {
            readBounded(inputStream)
        } else {
            ""
        }

        return normalizeResponseBody(body, responseCode, connection.url?.toString().orEmpty())
    }

    /**
     * Keep client apps stable: they usually JSONObject-parse the SDK string.
     * If SNA/vendor hops return empty/HTML, convert to MSG91-style JSON error.
     */
    private fun normalizeResponseBody(body: String, statusCode: Int, finalUrl: String): String {
        val trimmed = body.trim()
        if (looksLikeJson(trimmed)) {
            return trimmed
        }

        val snaMessage = extractErrorMessageFromUrl(finalUrl)
        val message = when {
            !snaMessage.isNullOrBlank() -> snaMessage
            trimmed.isEmpty() -> "Empty response from server (HTTP $statusCode)"
            else -> "Non-JSON response from server (HTTP $statusCode)"
        }

        return """{"type":"error","message":${jsonString(message)}}"""
    }

    private fun looksLikeJson(value: String): Boolean {
        if (value.isEmpty()) return false
        val first = value.first()
        return first == '{' || first == '['
    }

    private fun extractErrorMessageFromUrl(finalUrl: String): String? {
        val queryIndex = finalUrl.indexOf('?')
        if (queryIndex < 0 || queryIndex >= finalUrl.lastIndex) return null

        val params = LinkedHashMap<String, String>()
        for (pair in finalUrl.substring(queryIndex + 1).split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq < 0) pair else pair.substring(0, eq)
            val rawVal = if (eq < 0) "" else pair.substring(eq + 1)
            val key = decodeQueryComponent(rawKey)
            val value = decodeQueryComponent(rawVal.replace('+', ' '))
            params[key] = value
        }

        val status = params["status"]?.uppercase()
        if (status != "ERROR") return null
        return params["message"]?.takeIf { it.isNotBlank() }
            ?: params["detailMessage"]?.takeIf { it.isNotBlank() }
    }

    private fun decodeQueryComponent(value: String): String {
        return try {
            java.net.URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value
        }
    }

    private fun jsonString(value: String): String {
        val escaped = buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
        }
        return "\"$escaped\""
    }

    private fun applyTimeouts(connection: HttpURLConnection) {
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
    }

    private fun applyHeaders(connection: HttpURLConnection, headers: Map<String, String>) {
        headers.forEach { (key, value) ->
            if (isSafeHeader(key, value)) {
                connection.setRequestProperty(key, value)
            }
        }
    }

    private fun isSafeHeader(key: String, value: String): Boolean {
        if (key.isBlank()) return false
        return !key.contains('\r') && !key.contains('\n') &&
            !value.contains('\r') && !value.contains('\n')
    }

    @Throws(IOException::class)
    private fun parseHttpUrl(urlString: String): URL {
        val url = try {
            URL(urlString)
        } catch (e: Exception) {
            // Do not include the URL: it may contain credentials (tokenAuth).
            throw IOException("Invalid URL", e)
        }
        val scheme = url.protocol?.lowercase()
        if (scheme != "https" && scheme != "http") {
            throw IOException("Only HTTP/HTTPS URLs are allowed")
        }
        if (url.host.isNullOrBlank()) {
            throw IOException("Missing host in URL")
        }
        if (!url.userInfo.isNullOrEmpty()) {
            throw IOException("URLs with embedded credentials are not allowed")
        }
        if (isLocalOrPrivateHost(url.host)) {
            throw IOException("Redirect/request host is not allowed: ${url.host}")
        }
        return url
    }

    private fun isLocalOrPrivateHost(host: String): Boolean {
        val normalized = host.trim().trim('[', ']').lowercase()
        if (normalized == "localhost" || normalized.endsWith(".localhost")) {
            return true
        }

        // Only inspect IP literals; public vendor hostnames are left to DNS/TLS handling.
        val isIpLiteral = normalized.contains(':') || normalized.matches(Regex("[0-9.]+"))
        if (!isIpLiteral) {
            return false
        }

        return try {
            val address = InetAddress.getByName(normalized)
            address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
        } catch (_: Exception) {
            true
        }
    }

    private fun resolveUrl(base: URL, location: String): String {
        val trimmed = location.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }
        if (trimmed.startsWith("//")) {
            return "${base.protocol}:$trimmed"
        }
        return URL(base, trimmed).toString()
    }

    private fun ensureRedirectBudget(redirectCount: Int) {
        if (redirectCount > MAX_REDIRECTS) {
            throw IOException("Too many redirects (max $MAX_REDIRECTS)")
        }
    }

    @Throws(IOException::class)
    private inline fun executeRequest(block: () -> String): String {
        try {
            return block()
        } catch (e: SocketTimeoutException) {
            throw IOException("Request timed out. Please check network and try again.", e)
        } catch (e: UnknownHostException) {
            throw IOException("Unable to resolve host. Please check network and try again.", e)
        } catch (e: SSLException) {
            throw IOException("Secure connection failed. Please try again.", e)
        } catch (e: SocketException) {
            throw IOException("Network connection failed: ${e.message ?: "socket error"}", e)
        } catch (e: InterruptedIOException) {
            Thread.currentThread().interrupt()
            throw IOException("Request interrupted or timed out. Please try again.", e)
        } catch (e: IOException) {
            // Keep existing clear messages; only fill blanks.
            if (e.message.isNullOrBlank()) {
                throw IOException("Network request failed", e)
            }
            throw e
        }
    }

    @Throws(IOException::class)
    private fun readBounded(inputStream: InputStream): String {
        return String(readBoundedBytes(inputStream, closeStream = true), UTF8)
    }

    @Throws(IOException::class)
    private fun readBoundedBytes(inputStream: InputStream, closeStream: Boolean): ByteArray {
        val stream = inputStream.buffered()
        try {
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8_192)
            var total = 0
            while (true) {
                val read = try {
                    stream.read(chunk)
                } catch (e: SocketException) {
                    // Connection closed by peer after sending body — treat as EOF if we have data.
                    if (total > 0) break else throw e
                }
                if (read < 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) {
                    throw IOException("Response body exceeds $MAX_RESPONSE_BYTES bytes")
                }
                buffer.write(chunk, 0, read)
            }
            return buffer.toByteArray()
        } finally {
            if (closeStream) {
                try {
                    stream.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun decodeChunked(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos < raw.size) {
            var crlfPos = -1
            for (i in pos until raw.size - 1) {
                if (raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte()) {
                    crlfPos = i
                    break
                }
            }
            if (crlfPos < 0) break

            var sizeLine = String(raw, pos, crlfPos - pos, ASCII).trim()
            val semi = sizeLine.indexOf(';')
            if (semi >= 0) {
                sizeLine = sizeLine.substring(0, semi).trim()
            }

            val chunkSize = try {
                sizeLine.toInt(16)
            } catch (_: NumberFormatException) {
                break
            }
            if (chunkSize == 0) break

            pos = crlfPos + 2
            if (pos + chunkSize > raw.size) break
            out.write(raw, pos, chunkSize)
            pos += chunkSize + 2
        }
        return if (out.size() > 0) out.toByteArray() else raw
    }
}
