package com.sonaflow.player.webengine

import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class RobotsRule(
    val allow: Boolean,
    val pattern: String
)

data class RobotsPolicy(
    val rules: List<RobotsRule>,
    val sitemaps: List<String>,
    val crawlDelayMs: Long = 0L,
    val fetchStatus: RobotsFetchStatus = RobotsFetchStatus.MISSING_ALLOW_ALL
) {
    /**
     * Evaluates path per RFC 9309:
     * Longest matching rule wins; if Allow and Disallow tie in length, Allow wins.
     */
    fun isPathAllowed(pathAndQuery: String): Boolean {
        if (rules.isEmpty()) return true
        val target = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"

        var bestMatchLen = -1
        var bestAllow = true

        for (rule in rules) {
            if (rule.pattern.isEmpty()) continue
            if (matchesRobotsPattern(target, rule.pattern)) {
                val specificity = rule.pattern.length
                if (specificity > bestMatchLen || (specificity == bestMatchLen && rule.allow)) {
                    bestMatchLen = specificity
                    bestAllow = rule.allow
                }
            }
        }
        return bestAllow
    }

    private fun matchesRobotsPattern(path: String, pattern: String): Boolean {
        val anchoredEnd = pattern.endsWith("$")
        val cleanPattern = if (anchoredEnd) pattern.dropLast(1) else pattern
        val regexBuilder = StringBuilder("^")
        for (ch in cleanPattern) {
            if (ch == '*') {
                regexBuilder.append(".*")
            } else {
                regexBuilder.append(Regex.escape(ch.toString()))
            }
        }
        if (anchoredEnd) {
            regexBuilder.append("$")
        }
        return runCatching { Regex(regexBuilder.toString()).containsMatchIn(path) }.getOrDefault(false)
    }

    companion object {
        val ALLOW_ALL = RobotsPolicy(emptyList(), emptyList(), 0L)

        fun parse(content: String, agentToken: String = "SonaFlowReader"): RobotsPolicy {
            val agentLower = agentToken.lowercase(Locale.US)
            val specificRules = mutableListOf<RobotsRule>()
            val wildcardRules = mutableListOf<RobotsRule>()
            val sitemaps = mutableListOf<String>()
            var specificDelayMs = 0L
            var wildcardDelayMs = 0L

            var inSpecificGroup = false
            var inWildcardGroup = false
            var seenRuleInCurrentGroup = false

            for (rawLine in content.lines()) {
                val line = rawLine.substringBefore("#").trim()
                if (line.isBlank()) {
                    inSpecificGroup = false
                    inWildcardGroup = false
                    seenRuleInCurrentGroup = false
                    continue
                }
                val colonIdx = line.indexOf(':')
                if (colonIdx <= 0) continue
                val field = line.substring(0, colonIdx).trim().lowercase(Locale.US)
                val value = line.substring(colonIdx + 1).trim()

                when (field) {
                    "user-agent" -> {
                        if (seenRuleInCurrentGroup) {
                            inSpecificGroup = false
                            inWildcardGroup = false
                            seenRuleInCurrentGroup = false
                        }
                        val ua = value.lowercase(Locale.US)
                        if (ua == "*") {
                            inWildcardGroup = true
                        } else if (ua == agentLower || agentLower.startsWith(ua)) {
                            inSpecificGroup = true
                        }
                    }

                    "disallow" -> {
                        seenRuleInCurrentGroup = true
                        if (value.isNotEmpty()) {
                            val rule = RobotsRule(allow = false, pattern = value)
                            if (inSpecificGroup) specificRules.add(rule)
                            if (inWildcardGroup) wildcardRules.add(rule)
                        }
                    }

                    "allow" -> {
                        seenRuleInCurrentGroup = true
                        if (value.isNotEmpty()) {
                            val rule = RobotsRule(allow = true, pattern = value)
                            if (inSpecificGroup) specificRules.add(rule)
                            if (inWildcardGroup) wildcardRules.add(rule)
                        }
                    }

                    "crawl-delay" -> {
                        seenRuleInCurrentGroup = true
                        val sec = value.toDoubleOrNull()
                        if (sec != null && sec > 0) {
                            val ms = (sec * 1000).toLong().coerceAtMost(5_000L)
                            if (inSpecificGroup) specificDelayMs = ms
                            if (inWildcardGroup) wildcardDelayMs = ms
                        }
                    }

                    "sitemap" -> {
                        if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
                            sitemaps.add(value)
                        }
                    }
                }
            }

            val effectiveRules = if (specificRules.isNotEmpty()) specificRules else wildcardRules
            val effectiveDelay = if (specificRules.isNotEmpty()) specificDelayMs else wildcardDelayMs
            return RobotsPolicy(
                rules = effectiveRules,
                sitemaps = sitemaps.distinct().take(5),
                crawlDelayMs = effectiveDelay,
                fetchStatus = RobotsFetchStatus.PARSED
            )
        }
    }
}

enum class RobotsFetchStatus {
    PARSED,
    MISSING_ALLOW_ALL,
    SERVER_AUTH_401,
    SERVER_FORBIDDEN_403,
    SERVER_RATE_LIMITED_429
}

data class RobotsEvaluation(
    val allowed: Boolean,
    val blockedByRobotsRule: Boolean = false,
    val httpStatusCode: Int? = null,
    val reason: String? = null
)

class RobotsTxtChecker(
    private val httpClient: SafeWebHttpClient
) {
    private data class CachedRobots(val policy: RobotsPolicy, val fetchedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CachedRobots>()

    suspend fun getPolicyForUrl(url: String): RobotsPolicy {
        val baseUrl = UrlSecurityValidator.extractCanonicalBaseUrl(url)
        val now = System.currentTimeMillis()
        cache[baseUrl]?.let { entry ->
            if ((now - entry.fetchedAtMs) < CACHE_TTL_MS) return entry.policy
        }

        val robotsUrl = "$baseUrl/robots.txt"
        val policy = runCatching {
            val resp = httpClient.fetchText(robotsUrl, checkRobots = false)
            when (resp.statusCode) {
                in 200..299 -> {
                    val lower = resp.body.take(400).lowercase(Locale.US)
                    if (lower.contains("<html") || lower.contains("<!doctype")) {
                        // Some sites return an HTML 200 soft-404 page instead of robots.txt
                        RobotsPolicy.ALLOW_ALL
                    } else {
                        RobotsPolicy.parse(resp.body)
                    }
                }
                401 -> RobotsPolicy(
                    rules = listOf(RobotsRule(allow = false, pattern = "/")),
                    sitemaps = emptyList(),
                    fetchStatus = RobotsFetchStatus.SERVER_AUTH_401
                )
                403 -> RobotsPolicy(
                    rules = listOf(RobotsRule(allow = false, pattern = "/")),
                    sitemaps = emptyList(),
                    fetchStatus = RobotsFetchStatus.SERVER_FORBIDDEN_403
                )
                429 -> RobotsPolicy(
                    rules = listOf(RobotsRule(allow = false, pattern = "/")),
                    sitemaps = emptyList(),
                    fetchStatus = RobotsFetchStatus.SERVER_RATE_LIMITED_429
                )
                else -> RobotsPolicy.ALLOW_ALL
            }
        }.getOrDefault(RobotsPolicy.ALLOW_ALL)

        cache[baseUrl] = CachedRobots(policy, now)
        return policy
    }

    suspend fun evaluateUrl(url: String): RobotsEvaluation {
        val policy = getPolicyForUrl(url)
        when (policy.fetchStatus) {
            RobotsFetchStatus.SERVER_AUTH_401 -> return RobotsEvaluation(
                allowed = false,
                blockedByRobotsRule = false,
                httpStatusCode = 401,
                reason = "الخادم يتطلب تسجيل دخول (HTTP 401 عند فحص robots.txt) — لا يتم تجاوز المصادقة"
            )
            RobotsFetchStatus.SERVER_FORBIDDEN_403 -> return RobotsEvaluation(
                allowed = false,
                blockedByRobotsRule = false,
                httpStatusCode = 403,
                reason = "الخادم أو جدار الحماية (WAF/Cloudflare) رفض الوصول التلقائي (HTTP 403) — لا يتم تجاوز أنظمة الحماية"
            )
            RobotsFetchStatus.SERVER_RATE_LIMITED_429 -> return RobotsEvaluation(
                allowed = false,
                blockedByRobotsRule = false,
                httpStatusCode = 429,
                reason = "الموقع يحدّ من معدل الطلبات حالياً (HTTP 429) — حاول لاحقاً"
            )
            else -> Unit
        }

        val uri = runCatching { URI(url) }.getOrNull() ?: return RobotsEvaluation(
            allowed = false,
            reason = "الرابط غير صالح"
        )
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotBlank() } ?: "/")
            if (!uri.rawQuery.isNullOrBlank()) {
                append("?").append(uri.rawQuery)
            }
        }
        val pathAllowed = policy.isPathAllowed(path)
        return if (pathAllowed) {
            RobotsEvaluation(allowed = true)
        } else {
            RobotsEvaluation(
                allowed = false,
                blockedByRobotsRule = true,
                reason = "يمنع ملف robots.txt الخاص بالموقع الفهرسة التلقائية للمسار ($path)"
            )
        }
    }

    suspend fun isUrlAllowed(url: String): Boolean = evaluateUrl(url).allowed

    companion object {
        private const val CACHE_TTL_MS = 30 * 60 * 1000L
    }
}
