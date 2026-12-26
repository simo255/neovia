package io.github.maxhayim.tvhub.data

import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.UnknownHostException
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

/** Plain HttpURLConnection: no extra library for a few GETs. Gzip is detected by its magic bytes, so .xml.gz guides work. */
object Http {
    class HttpError(message: String) : IOException(message)

    internal data class Origin(val scheme: String, val host: String, val port: Int)

    internal var resolveHost: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }
    internal var connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }

    internal fun isForbiddenAddress(addr: InetAddress): Boolean =
        addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isAnyLocalAddress

    internal fun isPrivateAddress(addr: InetAddress): Boolean =
        addr.isSiteLocalAddress || (addr is Inet6Address && (addr.address[0].toInt() and 0xFE) == 0xFC)

    internal fun parseHttpUri(raw: String): URI {
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) {
            throw HttpError("The address is not valid")
        }
        val uri = try { URI(raw) } catch (_: URISyntaxException) {
            throw HttpError("The address is not valid")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw HttpError("The address must start with http:// or https://")
        }
        if (uri.host.isNullOrBlank() || (uri.port != -1 && uri.port !in 1..65535)) {
            throw HttpError("The address is not valid")
        }
        return uri
    }

    internal fun originOf(uri: URI): Origin {
        val scheme = uri.scheme.lowercase()
        val host = uri.host.lowercase()
        val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
        return Origin(scheme, host, port)
    }

    /** Resolves and validates [uri]. Returns true if any resolved address is a private LAN address. */
    internal fun validateTarget(uri: URI, allowPrivate: Boolean): Boolean {
        val host = uri.host.removePrefix("[").removeSuffix("]")
        val addresses = try { resolveHost(host) } catch (e: IOException) { throw friendly(e) }
        if (addresses.isEmpty()) throw HttpError("Can't find that server. Check the address and the TV's network")
        var hasPrivate = false
        for (addr in addresses) {
            if (isForbiddenAddress(addr)) {
                throw HttpError("Blocked a request to a local or restricted network address")
            }
            if (isPrivateAddress(addr)) {
                if (!allowPrivate) {
                    throw HttpError("Blocked a request to a private network address")
                }
                hasPrivate = true
            }
        }
        return hasPrivate
    }

    fun validateUrl(url: String, allowPrivate: Boolean = true): Boolean =
        validateTarget(parseHttpUri(url), allowPrivate)

    /** True if [url] is a valid HTTP(S) URL resolving to a permitted private LAN address. */
    fun isPrivateOrigin(url: String): Boolean = runCatching {
        val uri = parseHttpUri(url.trim())
        val host = uri.host.removePrefix("[").removeSuffix("]")
        val addresses = resolveHost(host)
        addresses.isNotEmpty() && addresses.none { isForbiddenAddress(it) } && addresses.any { isPrivateAddress(it) }
    }.getOrDefault(false)

    fun open(
        url: String,
        maxBytes: Long,
        headers: Map<String, String> = emptyMap(),
        allowPrivate: Boolean = true,
    ): InputStream {
        var current = url
        var currentHeaders = headers
        var canAccessPrivate = allowPrivate
        repeat(6) {
            val currentUri = parseHttpUri(current)
            val isPrivateHop = validateTarget(currentUri, canAccessPrivate)
            if (!isPrivateHop) canAccessPrivate = false
            val currentUrl = currentUri.toURL()
            val c = connectionFactory(currentUrl)
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            val userAgent = currentHeaders.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                ?: "TVHub/1.0 (Android TV)"
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept-Encoding", "gzip")
            currentHeaders.forEach { (k, v) -> if (!k.equals("User-Agent", ignoreCase = true)) c.setRequestProperty(k, v) }
            val code = try { c.responseCode } catch (e: IOException) { c.disconnect(); throw friendly(e) }
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrEmpty()) throw HttpError("The server redirected without saying where")
                val nextUrl = try { URL(currentUrl, loc) } catch (_: Exception) {
                    throw HttpError("The server redirected to an unsupported address")
                }
                val nextUri = try { parseHttpUri(nextUrl.toString()) } catch (_: HttpError) {
                    throw HttpError("The server redirected to an unsupported address")
                }
                if (currentUri.scheme.equals("https", ignoreCase = true) && nextUri.scheme.equals("http", ignoreCase = true)) {
                    throw HttpError("Blocked an insecure redirect from HTTPS to HTTP")
                }
                if (originOf(nextUri) != originOf(currentUri)) {
                    currentHeaders = emptyMap()
                }
                current = nextUri.toString()
                return@repeat
            }
            if (code !in 200..299) {
                c.disconnect()
                throw HttpError(
                    when (code) {
                        401, 403 -> "The server refused access (HTTP $code). Check the address, or the server's allowed networks"
                        404 -> "Nothing at that address (HTTP 404)"
                        else -> "The server answered HTTP $code"
                    }
                )
            }
            val raw = BufferedInputStream(Limited(c.inputStream, maxBytes), 64 * 1024)
            raw.mark(2)
            val b0 = raw.read(); val b1 = raw.read()
            raw.reset()
            return if (b0 == 0x1f && b1 == 0x8b) Limited(GZIPInputStream(raw, 64 * 1024), maxBytes * 8) else raw
        }
        throw HttpError("Too many redirects")
    }

    fun text(url: String, maxBytes: Long = 4L * 1024 * 1024, allowPrivate: Boolean = true): String =
        open(url, maxBytes, allowPrivate = allowPrivate).use { it.readBytes().toString(Charsets.UTF_8) }

    fun friendly(e: Throwable): IOException = when (e) {
        is HttpError -> e
        is UnknownHostException -> HttpError("Can't find that server. Check the address and the TV's network")
        is SocketTimeoutException -> HttpError("The server took too long to answer")
        is SSLException -> HttpError("The secure connection failed (certificate or TLS problem)")
        is java.net.ConnectException -> HttpError("Can't connect to the server. Is it running and reachable from the TV?")
        is TooLarge -> HttpError(e.message ?: "The file is too large")
        is IOException -> HttpError("Network error: ${e.javaClass.simpleName}")
        else -> HttpError("Unexpected error: ${e.javaClass.simpleName}")
    }

    class TooLarge(message: String) : IOException(message)

    /** Stops a download that grows past what a TV should hold. */
    private class Limited(input: InputStream, private val max: Long) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) bump(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) bump(it.toLong()) }
        private fun bump(n: Long) { count += n; if (count > max) throw TooLarge("The file is larger than ${max / (1024 * 1024)} MB") }
    }
}
