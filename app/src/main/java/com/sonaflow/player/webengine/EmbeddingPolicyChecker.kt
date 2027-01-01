package com.sonaflow.player.webengine

import java.util.Locale

data class EmbeddingDecision(
    val allowed: Boolean,
    val reason: String? = null
)

/**
 * Evaluates whether a website permits embedded viewing inside an in-app browser fallback:
 * - Strictly refuses embedding if the page is blocked by CAPTCHA, anti-bot, paywall, or HTTP 401/403.
 * - Respects X-Frame-Options (DENY / SAMEORIGIN) and CSP frame-ancestors directives.
 */
object EmbeddingPolicyChecker {

    fun evaluate(
        response: SafeHttpResponse,
        accessCheck: AccessCheckResult
    ): EmbeddingDecision {
        if (!accessCheck.isAllowed || accessCheck.isRestricted) {
            return EmbeddingDecision(
                allowed = false,
                reason = accessCheck.reason ?: "الموقع مقيّد الوصول ولا يسمح بالتضمين أو التجاوز"
            )
        }

        if (response.statusCode !in 200..299) {
            return EmbeddingDecision(
                allowed = false,
                reason = "استجاب الخادم برمز HTTP ${response.statusCode} — التصفح المدمج غير متاح"
            )
        }

        val xfo = response.headers["x-frame-options"]?.lowercase(Locale.US)?.trim().orEmpty()
        if (xfo.contains("deny") || xfo.contains("sameorigin")) {
            return EmbeddingDecision(
                allowed = false,
                reason = "الموقع يمنع التضمين داخل التطبيقات عبر ترويسة X-Frame-Options ($xfo)"
            )
        }

        val csp = response.headers["content-security-policy"]?.lowercase(Locale.US).orEmpty()
        if (csp.contains("frame-ancestors")) {
            val directive = csp
                .split(";")
                .map { it.trim() }
                .firstOrNull { it.startsWith("frame-ancestors") }
                .orEmpty()
            val sources = directive.removePrefix("frame-ancestors").trim()
            val explicitlyOpen = sources == "*" || sources.split(Regex("\\s+")).any { it == "*" || it == "https:" }
            if (sources.isNotBlank() && !explicitlyOpen) {
                return EmbeddingDecision(
                    allowed = false,
                    reason = "سياسة أمان المحتوى (CSP frame-ancestors) تمنع تضمين هذا الموقع داخل التطبيق"
                )
            }
        }

        return EmbeddingDecision(allowed = true)
    }
}
