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
    val crawlDelayMs: Long = 0L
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
                crawlDelayMs = effectiveDelay
            )
        }
    }
}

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
                in 200..299 -> RobotsPolicy.parse(resp.body)
                401, 403 -> RobotsPolicy(
                    rules = listOf(RobotsRule(allow = false, pattern = "/")),
                    sitemaps = emptyList()
                )
                else -> RobotsPolicy.ALLOW_ALL
            }
        }.getOrDefault(RobotsPolicy.ALLOW_ALL)

        cache[baseUrl] = CachedRobots(policy, now)
        return policy
    }

    suspend fun isUrlAllowed(url: String): Boolean {
        val policy = getPolicyForUrl(url)
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotBlank() } ?: "/")
            if (!uri.rawQuery.isNullOrBlank()) {
                append("?").append(uri.rawQuery)
            }
        }
        return policy.isPathAllowed(path)
    }

    companion object {
        private const val CACHE_TTL_MS = 30 * 60 * 1000L
    }
}
