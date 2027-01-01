package com.sonaflow.player.webengine

import java.net.URI
import java.util.Locale

data class AccessCheckResult(
    val isAllowed: Boolean,
    val isRestricted: Boolean = false,
    val reason: String? = null
)

/**
 * Detects CAPTCHAs, anti-bot walls, paywalls, authentication gates, and HTTP access denials.
 * Strictly refuses to bypass any access control or protection mechanism.
 */
object AccessRestrictionDetector {

    private val BOT_CHALLENGE_MARKERS = listOf(
        "cf-turnstile",
        "challenges.cloudflare.com",
        "/cdn-cgi/challenge-platform",
        "_cf_chl_opt",
        "just a moment...",
        "checking your browser before accessing",
        "verify you are human",
        "verify you are a human",
        "are you a robot",
        "g-recaptcha",
        "h-captcha",
        "captcha-delivery.com",
        "datadome",
        "perimeterx",
        "px-captcha",
        "access denied | cloudflare",
        "enable javascript and cookies to continue"
    )

    private val PAYWALL_MARKERS = listOf(
        "\"isaccessibleforfree\":false",
        "\"isaccessibleforfree\": false",
        "\"isaccessibleforfree\":\"false\"",
        "\"isaccessibleforfree\": \"false\"",
        "subscriber-only",
        "subscribe to read the full"
    )

    private val LOGIN_PATH_SEGMENTS = listOf(
        "/login",
        "/signin",
        "/sign-in",
        "/auth/login",
        "/account/login",
        "/wp-login.php"
    )

    fun inspect(
        requestedUrl: String,
        finalUrl: String,
        statusCode: Int,
        body: String
    ): AccessCheckResult {
        when (statusCode) {
            401 -> return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "الموقع يتطلب تسجيل دخول (HTTP 401) — لا يتم تجاوز قيود المصادقة"
            )
            402 -> return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "المحتوى مدفوع أو يتطلب اشتراكاً (HTTP 402)"
            )
            403 -> return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "الموقع يمنع الوصول التلقائي أو محمي بجدار حماية (HTTP 403)"
            )
            429 -> return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "الموقع يفرض حدّاً لمعدل الطلبات حالياً (HTTP 429) — حاول لاحقاً"
            )
            451 -> return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "المحتوى غير متاح لأسباب قانونية أو جغرافية (HTTP 451)"
            )
        }

        val lowerBody = body.take(40_000).lowercase(Locale.US)

        // Check for CAPTCHA / anti-bot challenge pages (typically short HTML shells with challenge markers)
        val hasChallengeMarker = BOT_CHALLENGE_MARKERS.any { lowerBody.contains(it) }
        if (hasChallengeMarker && (body.length < 35_000 || lowerBody.contains("<title>just a moment") || lowerBody.contains("cf-challenge"))) {
            return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "الموقع محمي بتحقق بشري (CAPTCHA / Anti-Bot) — لا يتم تجاوز أنظمة الحماية"
            )
        }

        // Check for explicit Schema.org paywall declaration
        if (PAYWALL_MARKERS.any { lowerBody.contains(it) } && body.length < 60_000) {
            return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "هذا المحتوى محمي بجدار دفع (Paywall) — لا يتم تجاوز الاشتراكات المدفوعة"
            )
        }

        // Check if redirected to a login wall
        val reqPath = runCatching { URI(requestedUrl).path?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
        val finalPath = runCatching { URI(finalUrl).path?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
        val redirectedToLogin = LOGIN_PATH_SEGMENTS.any { seg ->
            finalPath.contains(seg) && !reqPath.contains(seg)
        }
        if (redirectedToLogin && lowerBody.contains("type=\"password\"")) {
            return AccessCheckResult(
                isAllowed = false,
                isRestricted = true,
                reason = "تم التوجيه إلى صفحة تسجيل دخول — الموقع يتطلب حساباً مصرحاً به"
            )
        }

        if (statusCode !in 200..299) {
            return AccessCheckResult(
                isAllowed = false,
                isRestricted = false,
                reason = "أرجع الخادم رمز خطأ HTTP $statusCode"
            )
        }

        return AccessCheckResult(isAllowed = true)
    }
}
