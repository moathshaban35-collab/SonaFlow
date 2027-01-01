package com.sonaflow.player.webengine

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

data class SitemapUrlEntry(
    val url: String,
    val title: String,
    val category: String,
    val imageUrl: String,
    val lastModText: String,
    val lastModMs: Long
)

/**
 * Discovers and parses standard XML Sitemaps (<urlset>) and Sitemap Indexes (<sitemapindex>)
 * per sitemaps.org protocol, respecting SSRF validation and robots.txt rules.
 */
object SitemapParser {

    private val SKIP_SEGMENTS = setOf(
        "login", "signin", "signup", "register", "cart", "checkout", "account",
        "privacy", "terms", "cookie", "contact", "about", "tag", "tags", "author",
        "wp-content", "wp-includes", "cdn-cgi", "search", "feed"
    )

    fun looksLikeSitemap(contentType: String, body: String): Boolean {
        val head = body.take(1200).lowercase(Locale.US)
        return head.contains("<urlset") || head.contains("<sitemapindex")
    }

    fun parseSitemapIndex(xml: String, baseUrl: String): List<String> {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val entries = doc.select("sitemap").mapNotNull { el ->
            val loc = el.selectFirst("loc")?.text()?.trim().orEmpty()
            val safeLoc = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(loc) }.getOrNull()
                ?: return@mapNotNull null
            if (!UrlSecurityValidator.isSameOriginOrSubdomain(baseUrl, safeLoc)) return@mapNotNull null
            val lastModMs = RssAtomParser.parseDateMillis(el.selectFirst("lastmod")?.text())
            safeLoc to lastModMs
        }
        return entries
            .sortedByDescending { it.second }
            .map { it.first }
            .distinct()
            .take(3)
    }

    fun parseUrlSet(xml: String, baseUrl: String, maxEntries: Int = 30): List<SitemapUrlEntry> {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val parsed = doc.select("url").mapNotNull { el ->
            val loc = el.selectFirst("loc")?.text()?.trim().orEmpty()
            val safeLoc = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(loc) }.getOrNull()
                ?: return@mapNotNull null
            if (!UrlSecurityValidator.isSameOriginOrSubdomain(baseUrl, safeLoc)) return@mapNotNull null
            if (safeLoc.trimEnd('/').equals(baseUrl.trimEnd('/'), ignoreCase = true)) return@mapNotNull null

            val lowerPath = runCatching { URI(safeLoc).path?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
            if (lowerPath.endsWith(".jpg") || lowerPath.endsWith(".png") || lowerPath.endsWith(".pdf") || lowerPath.endsWith(".xml")) {
                return@mapNotNull null
            }
            val segments = lowerPath.split("/").filter { it.isNotBlank() }
            if (segments.any { it in SKIP_SEGMENTS }) return@mapNotNull null

            val newsTitle = el.selectFirst("news|title")?.text()?.trim().orEmpty()
            val imageTitle = el.selectFirst("image|title")?.text()?.trim().orEmpty()
            val title = newsTitle.ifBlank { imageTitle }.ifBlank { slugToReadableTitle(safeLoc) }
            if (title.length < 3) return@mapNotNull null

            val imageLoc = el.selectFirst("image|loc")?.text()?.trim().orEmpty()
            val safeImage = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(imageLoc) }.getOrNull().orEmpty()

            val lastModRaw = el.selectFirst("lastmod")?.text()?.trim().orEmpty()
            val lastModMs = RssAtomParser.parseDateMillis(lastModRaw)
            val category = extractCategoryHint(segments)

            SitemapUrlEntry(
                url = safeLoc,
                title = title,
                category = category,
                imageUrl = safeImage,
                lastModText = RssAtomParser.formatDisplayDate(lastModRaw, lastModMs),
                lastModMs = lastModMs
            )
        }

        return parsed
            .distinctBy { it.url.trimEnd('/') }
            .sortedByDescending { it.lastModMs }
            .take(maxEntries)
    }

    suspend fun discoverAndExtract(
        httpClient: SafeWebHttpClient,
        sitemapCandidates: List<String>,
        canonicalBaseUrl: String,
        maxItems: Int = 25
    ): List<ExtractedWebsiteItem> {
        val collected = linkedMapOf<String, SitemapUrlEntry>()
        val queue = ArrayDeque<String>()
        sitemapCandidates.distinct().take(3).forEach { queue.addLast(it) }
        val visited = mutableSetOf<String>()

        while (queue.isNotEmpty() && visited.size < 4 && collected.size < maxItems) {
            val target = queue.removeFirst()
            if (!visited.add(target)) continue
            val resp = runCatching {
                httpClient.fetchText(target, checkRobots = true, acceptHeader = "application/xml,text/xml;q=0.9,*/*;q=0.5")
            }.getOrNull() ?: continue
            if (resp.statusCode !in 200..299 || !looksLikeSitemap(resp.contentType, resp.body)) continue

            val head = resp.body.take(1200).lowercase(Locale.US)
            if (head.contains("<sitemapindex")) {
                parseSitemapIndex(resp.body, canonicalBaseUrl).forEach { child ->
                    if (child !in visited) queue.addLast(child)
                }
            } else {
                parseUrlSet(resp.body, canonicalBaseUrl, maxItems).forEach { entry ->
                    collected.putIfAbsent(entry.url.trimEnd('/'), entry)
                }
            }
        }

        return collected.values.take(maxItems).map { entry ->
            ExtractedWebsiteItem(
                url = entry.url,
                title = entry.title,
                summary = "",
                imageUrl = entry.imageUrl,
                category = entry.category,
                publishedAtText = entry.lastModText,
                publishedAtMs = entry.lastModMs
            )
        }
    }

    fun slugToReadableTitle(url: String): String {
        val path = runCatching { URI(url).rawPath.orEmpty() }.getOrDefault("")
        val lastSeg = path.trimEnd('/').substringAfterLast('/')
            .substringBeforeLast(".html")
            .substringBeforeLast(".htm")
            .substringBeforeLast(".php")
        if (lastSeg.isBlank()) return ""
        val decoded = runCatching { URLDecoder.decode(lastSeg, "UTF-8") }.getOrDefault(lastSeg)
        val cleaned = decoded
            .replace('-', ' ')
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.all { it.isDigit() }) return ""
        return cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            .take(140)
    }

    private fun extractCategoryHint(segments: List<String>): String {
        if (segments.size < 2) return ""
        val first = segments.first()
        if (first.length !in 2..28 || first.all { it.isDigit() }) return ""
        return first.replace('-', ' ').replace('_', ' ')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
    }
}
