package com.mediarenamer.app.metadata

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList

class CancellationToken {
    @Volatile var isCancelled = false
        private set
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun cancel() { isCancelled = true; listeners.forEach { runCatching(it) } }
    fun onCancel(l: () -> Unit) { listeners.add(l); if (isCancelled) runCatching(l) }
    fun remove(l: () -> Unit) { listeners.remove(l) }
}

data class HttpResponse(val code: Int, val body: String, val retryAfter: String? = null)

/** Injectable so tests run offline. Implementations throw [IOException] on network failure. */
fun interface HttpTransport {
    fun get(url: String, token: CancellationToken): HttpResponse
}

class UrlConnectionTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxBytes: Int = 2_000_000,
) : HttpTransport {
    override fun get(url: String, token: CancellationToken): HttpResponse {
        require(url.startsWith("https://")) { "HTTPS required" }
        if (token.isCancelled) throw IOException("cancelled")
        val conn = URL(url).openConnection() as HttpURLConnection
        val abort = { conn.disconnect() }
        token.onCancel(abort)
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "MediaRenamer")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { readLimited(it) } ?: ""
            return HttpResponse(code, body, conn.getHeaderField("Retry-After"))
        } finally {
            token.remove(abort)
            conn.disconnect()
        }
    }

    private fun readLimited(s: InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > maxBytes) throw IOException("response too large")
        }
        return out.toString("UTF-8")
    }
}

object Redactor {
    private val secretParams = Regex("""(?i)((?:api_key|apikey|key|token|access_token)=)[^&\s"']+""")
    private val bearer = Regex("""(?i)(bearer\s+)[^\s"']+""")
    fun redact(text: String): String = text.replace(secretParams, "$1***").replace(bearer, "$1***")
}

internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

/** Shared request execution and error mapping. Messages never contain URLs or keys. */
internal fun <T> execute(
    transport: HttpTransport,
    url: String,
    token: CancellationToken,
    parse: (String) -> T,
): ApiResult<T> {
    if (token.isCancelled) return err(ErrorKind.CANCELLED, "Cancelled")
    val r = try {
        transport.get(url, token)
    } catch (e: java.io.InterruptedIOException) {
        return if (token.isCancelled) err(ErrorKind.CANCELLED, "Cancelled") else err(ErrorKind.TIMEOUT, "Request timed out")
    } catch (e: IOException) {
        return if (token.isCancelled) err(ErrorKind.CANCELLED, "Cancelled")
        else err(ErrorKind.NETWORK, Redactor.redact("Network error: ${e.javaClass.simpleName}"))
    }
    if (token.isCancelled) return err(ErrorKind.CANCELLED, "Cancelled")
    return when (r.code) {
        in 200..299 -> try {
            ApiResult.Ok(parse(r.body))
        } catch (e: Exception) {
            err(ErrorKind.BAD_RESPONSE, "Unexpected response format")
        }
        404 -> err(ErrorKind.NOT_FOUND, "Not found")
        401, 403 -> err(ErrorKind.UNAUTHORIZED, "API key rejected")
        429 -> ApiResult.Err(MetadataError(ErrorKind.RATE_LIMITED, "Rate limited; try again later", r.retryAfter?.trim()?.toIntOrNull()))
        in 500..599 -> err(ErrorKind.SERVER, "Provider error (HTTP ${r.code})")
        else -> err(ErrorKind.BAD_RESPONSE, "Unexpected HTTP ${r.code}")
    }
}

private fun err(kind: ErrorKind, msg: String) = ApiResult.Err(MetadataError(kind, msg))
