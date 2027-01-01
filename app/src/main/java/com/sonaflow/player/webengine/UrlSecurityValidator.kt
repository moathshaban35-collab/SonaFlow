package com.sonaflow.player.webengine

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

class UnsafeUrlException(message: String) : SecurityException(message)

/**
 * Strict SSRF & URL Safety Validator:
 * - Only permits http/https schemes without embedded credentials.
 * - Blocks localhost, internal domains, link-local cloud metadata (169.254.169.254),
 *   RFC1918 private networks, CGNAT (100.64.0.0/10), IPv6 ULA/loopback/link-local,
 *   and IPv4-mapped IPv6 private addresses.
 * - Re-validated on DNS resolution AND on every HTTP redirect hop.
 */
object UrlSecurityValidator {

    private val ALLOWED_PORTS = setOf(-1, 80, 443, 8080, 8443)
    private val FORBIDDEN_HOSTS = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
        "metadata.google.internal",
        "metadata.goog",
        "instance-data"
    )
    private val FORBIDDEN_SUFFIXES = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".home.arpa",
        ".lan",
        ".corp"
    )

    fun normalizeAndValidateSyntax(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) {
            throw UnsafeUrlException("يرجى إدخال رابط موقع صالح")
        }
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) {
            throw UnsafeUrlException("الرابط يحتوي على أحرف غير صالحة")
        }

        val withScheme = if (trimmed.contains("://")) {
            trimmed
        } else if (trimmed.contains(":") && !trimmed.substringBefore(":").contains(".")) {
            // Reject schemes like javascript:, file:, data:, tel:, mailto:
            throw UnsafeUrlException("يُسمح فقط بروابط HTTP و HTTPS الآمنة")
        } else {
            "https://$trimmed"
        }

        val uri = runCatching { URI(withScheme).normalize() }.getOrElse {
            throw UnsafeUrlException("صيغة الرابط غير صالحة")
        }

        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") {
            throw UnsafeUrlException("يُسمح فقط ببروتوكول HTTP أو HTTPS")
        }

        if (!uri.rawUserInfo.isNullOrBlank()) {
            throw UnsafeUrlException("غير مسموح ببيانات اعتماد مضمّنة داخل الرابط")
        }

        val rawHost = uri.host?.trim()?.lowercase(Locale.US)?.trimEnd('.')
            ?: throw UnsafeUrlException("تعذر قراءة اسم النطاق من الرابط")
        if (rawHost.isBlank()) {
            throw UnsafeUrlException("اسم النطاق غير صالح")
        }

        if (rawHost in FORBIDDEN_HOSTS || FORBIDDEN_SUFFIXES.any { rawHost.endsWith(it) }) {
            throw UnsafeUrlException("ممنوع الاتصال بعناوين محلية أو داخلية (حماية SSRF)")
        }

        val port = uri.port
        if (port !in ALLOWED_PORTS) {
            throw UnsafeUrlException("المنفذ ($port) غير مسموح به لأسباب أمنية")
        }

        // If the host is a literal IP, validate immediately before any DNS/socket activity
        val strippedLiteral = rawHost.removePrefix("[").removeSuffix("]")
        if (looksLikeIpLiteral(strippedLiteral)) {
            val literalAddr = runCatching { InetAddress.getByName(strippedLiteral) }.getOrNull()
                ?: throw UnsafeUrlException("عنوان IP غير صالح")
            if (!isSafePublicAddress(literalAddr)) {
                throw UnsafeUrlException("تم حظر الاتصال بعنوان IP خاص أو محلي (حماية SSRF)")
            }
        } else if (!rawHost.contains(".")) {
            throw UnsafeUrlException("يرجى إدخال اسم نطاق عام مكتمل (مثل example.com)")
        }

        return uri.toASCIIString()
    }

    fun extractCanonicalBaseUrl(validatedUrl: String): String {
        val uri = URI(validatedUrl)
        val scheme = uri.scheme.lowercase(Locale.US)
        val host = uri.host.lowercase(Locale.US)
        val portPart = when {
            uri.port == -1 -> ""
            scheme == "http" && uri.port == 80 -> ""
            scheme == "https" && uri.port == 443 -> ""
            else -> ":${uri.port}"
        }
        return "$scheme://$host$portPart"
    }

    fun isSameOriginOrSubdomain(baseUrl: String, targetUrl: String): Boolean {
        val baseHost = runCatching { URI(baseUrl).host?.lowercase(Locale.US)?.removePrefix("www.") }.getOrNull()
            ?: return false
        val targetHost = runCatching { URI(targetUrl).host?.lowercase(Locale.US)?.removePrefix("www.") }.getOrNull()
            ?: return false
        return targetHost == baseHost || targetHost.endsWith(".$baseHost")
    }

    fun resolveAndValidateHost(host: String): List<InetAddress> {
        val normalizedHost = host.trim().lowercase(Locale.US).trimEnd('.')
        if (normalizedHost.isBlank() ||
            normalizedHost in FORBIDDEN_HOSTS ||
            FORBIDDEN_SUFFIXES.any { normalizedHost.endsWith(it) }
        ) {
            throw UnsafeUrlException("تم حظر النطاق المحلي ($host) لحماية التطبيق من SSRF")
        }

        val addresses = InetAddress.getAllByName(normalizedHost).toList()
        if (addresses.isEmpty()) {
            throw UnsafeUrlException("تعذر حل عنوان الخادم ($host)")
        }

        for (addr in addresses) {
            if (!isSafePublicAddress(addr)) {
                throw UnsafeUrlException("تم حظر الاتصال لأن النطاق يشير إلى عنوان شبكة خاص أو محلي (SSRF)")
            }
        }
        return addresses
    }

    fun isSafePublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }

        return when (address) {
            is Inet4Address -> isSafePublicIpv4Bytes(address.address)
            is Inet6Address -> isSafePublicIpv6Bytes(address.address)
            else -> false
        }
    }

    private fun isSafePublicIpv4Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF

        return when {
            b0 == 0 -> false                                    // 0.0.0.0/8 ("this" network)
            b0 == 10 -> false                                   // 10.0.0.0/8 (RFC1918 private)
            b0 == 100 && (b1 and 0xC0) == 64 -> false           // 100.64.0.0/10 (Carrier-Grade NAT)
            b0 == 127 -> false                                  // 127.0.0.0/8 (Loopback)
            b0 == 169 && b1 == 254 -> false                     // 169.254.0.0/16 (Link-local / Cloud Metadata)
            b0 == 172 && b1 in 16..31 -> false                  // 172.16.0.0/12 (RFC1918 private)
            b0 == 192 && b1 == 0 && b2 == 0 -> false            // 192.0.0.0/24 (IETF protocol assignments)
            b0 == 192 && b1 == 0 && b2 == 2 -> false            // 192.0.2.0/24 (TEST-NET-1)
            b0 == 192 && b1 == 168 -> false                     // 192.168.0.0/16 (RFC1918 private)
            b0 == 198 && (b1 == 18 || b1 == 19) -> false        // 198.18.0.0/15 (Benchmarking)
            b0 == 198 && b1 == 51 && b2 == 100 -> false         // 198.51.100.0/24 (TEST-NET-2)
            b0 == 203 && b1 == 0 && b2 == 113 -> false          // 203.0.113.0/24 (TEST-NET-3)
            b0 >= 224 -> false                                  // Multicast & Reserved (224.0.0.0 - 255.255.255.255)
            else -> true
        }
    }

    private fun isSafePublicIpv6Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF

        // Check IPv4-mapped IPv6 (::ffff:a.b.c.d)
        val isIpv4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF
        if (isIpv4Mapped) {
            return isSafePublicIpv4Bytes(bytes.copyOfRange(12, 16))
        }

        // Unspecified :: and loopback ::1
        val allZeroFirst15 = (0..14).all { bytes[it].toInt() == 0 }
        if (allZeroFirst15 && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1)) {
            return false
        }

        // Unique Local Addresses fc00::/7
        if ((b0 and 0xFE) == 0xFC) return false
        // Link-local fe80::/10
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return false
        // Site-local deprecated fec0::/10
        if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return false
        // Multicast ff00::/8
        if (b0 == 0xFF) return false
        // Documentation 2001:db8::/32
        if (b0 == 0x20 && b1 == 0x01 && (bytes[2].toInt() and 0xFF) == 0x0D && (bytes[3].toInt() and 0xFF) == 0xB8) {
            return false
        }

        return true
    }

    private fun looksLikeIpLiteral(host: String): Boolean {
        if (host.contains(":")) return true // IPv6 literal
        // Matches dotted IPv4, decimal-encoded IPv4, or hex/octal IPv4 like 0x7f000001 / 2130706433
        return host.matches(Regex("""^[\d.]+$""")) ||
            host.matches(Regex("""^0x[0-9a-f]+$"""))
    }
}
