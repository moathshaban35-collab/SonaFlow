package com.sonaflow.player.webengine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

data class SafeHttpResponse(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String,
    val body: String,
    val headers: Map<String, String> = emptyMap()
)

class AccessRestrictedException(message: String) : IOException(message)

/**
 * Hardened HTTP client dedicated to the Dynamic Website Integration Engine:
 * - Enforces SSRF protection at BOTH URL validation AND OkHttp DNS resolution time.
 * - Disables automatic redirects and manually re-validates every redirect Location (max 5 hops).
 * - Caps response body size to prevent OOM from oversized payloads.
 * - Respects robots.txt before fetching content URLs with accurate error diagnostics.
 */
class SafeWebHttpClient {

    private val safeDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            return UrlSecurityValidator.resolveAndValidateHost(hostname)
        }
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(safeDns)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(16, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    val robotsChecker: RobotsTxtChecker = RobotsTxtChecker(this)

    suspend fun fetchText(
        rawUrl: String,
        checkRobots: Boolean = true,
        acceptHeader: String = DEFAULT_ACCEPT
    ): SafeHttpResponse = withContext(Dispatchers.IO) {
        var currentUrl = UrlSecurityValidator.normalizeAndValidateSyntax(rawUrl)

        if (checkRobots) {
            val eval = robotsChecker.evaluateUrl(currentUrl)
            if (!eval.allowed) {
                throw AccessRestrictedException(eval.reason ?: "يمنع ملف robots.txt الفهرسة التلقائية لهذا المسار")
            }
        }

        for (hop in 0..MAX_REDIRECTS) {
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", acceptHeader)
                .header("Accept-Language", "ar,en-US;q=0.9,en;q=0.8")
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val code = response.code
                if (code in 300..399) {
                    val location = response.header("Location")
                        ?: throw IOException("إعادة توجيه غير مكتملة (HTTP $code)")
                    if (hop == MAX_REDIRECTS) {
                        throw IOException("تجاوز الموقع الحد الأقصى لعدد إعادة التوجيهات")
                    }
                    val resolvedTarget = runCatching {
                        URI(currentUrl).resolve(location).toASCIIString()
                    }.getOrElse {
                        throw UnsafeUrlException("رابط إعادة التوجيه غير صالح")
                    }
                    currentUrl = UrlSecurityValidator.normalizeAndValidateSyntax(resolvedTarget)
                    if (checkRobots) {
                        val eval = robotsChecker.evaluateUrl(currentUrl)
                        if (!eval.allowed) {
                            throw AccessRestrictedException(eval.reason ?: "تم التوجيه إلى مسار ممنوع في robots.txt")
                        }
                    }
                    return@use
                }

                val contentType = response.header("Content-Type").orEmpty()
                val headerMap = linkedMapOf<String, String>()
                for (i in 0 until response.headers.size) {
                    val name = response.headers.name(i).lowercase(java.util.Locale.US)
                    val value = response.headers.value(i)
                    headerMap[name] = if (headerMap.containsKey(name)) "${headerMap[name]}; $value" else value
                }
                val body = readBoundedBody(response.body)
                return@withContext SafeHttpResponse(
                    finalUrl = currentUrl,
                    statusCode = code,
                    contentType = contentType,
                    body = body,
                    headers = headerMap
                )
            }
        }

        throw IOException("تعذر إكمال الاتصال بالموقع")
    }

    private fun readBoundedBody(body: okhttp3.ResponseBody?): String {
        if (body == null) return ""
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total < MAX_BODY_BYTES) {
            val toRead = minOf(buffer.size, MAX_BODY_BYTES - total)
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        return out.toString(charset.name())
    }

    companion object {
        const val USER_AGENT =
            "SonaFlowReader/2.3 (+https://github.com/moathshaban35-collab/SonaFlow; Android)"
        private const val DEFAULT_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,application/json;q=0.8,*/*;q=0.5"
        private const val MAX_REDIRECTS = 5
        private const val MAX_BODY_BYTES = 3 * 1024 * 1024
    }
}
