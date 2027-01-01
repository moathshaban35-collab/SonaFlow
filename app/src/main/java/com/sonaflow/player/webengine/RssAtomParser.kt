package com.sonaflow.player.webengine

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URI
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ParsedFeedResult(
    val feedTitle: String,
    val feedDescription: String,
    val siteLink: String,
    val items: List<ExtractedWebsiteItem>,
    val categories: List<String>
)

/**
 * Universal RSS 2.0, RSS 1.0 (RDF), Atom 1.0, and Media-RSS parser built on Jsoup's XML parser.
 * Extracts articles, media enclosures, thumbnails, authors, categories, and timestamps.
 */
object RssAtomParser {

    fun looksLikeFeed(contentType: String, body: String): Boolean {
        val ct = contentType.lowercase(Locale.US)
        if (ct.contains("rss+xml") || ct.contains("atom+xml") || ct.contains("application/xml") || ct.contains("text/xml")) {
            val head = body.take(1200).lowercase(Locale.US)
            if (head.contains("<rss") || head.contains("<feed") || head.contains("<rdf:rdf")) return true
        }
        val trimmed = body.trimStart().take(600).lowercase(Locale.US)
        return (trimmed.startsWith("<?xml") || trimmed.startsWith("<rss") || trimmed.startsWith("<feed")) &&
            (trimmed.contains("<rss") || trimmed.contains("<feed") || trimmed.contains("<channel"))
    }

    fun parse(xml: String, feedUrl: String): ParsedFeedResult {
        val doc = Jsoup.parse(xml, feedUrl, Parser.xmlParser())
        val isAtom = doc.selectFirst("feed > entry") != null && doc.selectFirst("channel > item") == null

        return if (isAtom) {
            parseAtom(doc, feedUrl)
        } else {
            parseRss(doc, feedUrl)
        }
    }

    private fun parseRss(doc: org.jsoup.nodes.Document, feedUrl: String): ParsedFeedResult {
        val channel = doc.selectFirst("channel")
        val feedTitle = channel?.selectFirst("> title")?.text()?.trim().orEmpty()
        val feedDesc = channel?.selectFirst("> description")?.text()?.trim().orEmpty()
        val siteLink = channel?.selectFirst("> link")?.text()?.trim().orEmpty().ifBlank {
            UrlSecurityValidator.extractCanonicalBaseUrl(feedUrl)
        }

        val allCategories = linkedSetOf<String>()
        val items = doc.select("item").mapNotNull { item ->
            val title = cleanPlainText(item.selectFirst("title")?.text().orEmpty())
            val rawLink = item.selectFirst("link")?.text()?.trim().orEmpty()
                .ifBlank { item.selectFirst("guid[isPermaLink=true]")?.text()?.trim().orEmpty() }
                .ifBlank { item.selectFirst("guid")?.text()?.trim()?.takeIf { it.startsWith("http") }.orEmpty() }
            val resolvedLink = resolveSafeUrl(siteLink, rawLink) ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null

            val encodedHtml = item.selectFirst("content|encoded")?.text().orEmpty()
            val descHtml = item.selectFirst("description")?.text().orEmpty()
            val richHtml = if (encodedHtml.length > descHtml.length) encodedHtml else descHtml
            val fullText = htmlToReadableParagraphs(richHtml)
            val summary = fullText.lineSequence().firstOrNull { it.isNotBlank() }?.take(280).orEmpty()

            val imageUrl = extractFeedImage(item, richHtml, siteLink)
            val (mediaUrl, mediaType) = extractFeedMedia(item, siteLink)

            val category = item.select("category")
                .map { it.text().trim() }
                .firstOrNull { it.isNotBlank() && it.length <= 40 }
                .orEmpty()
            if (category.isNotBlank()) allCategories.add(category)

            val author = item.selectFirst("dc|creator")?.text()?.trim().orEmpty()
                .ifBlank { item.selectFirst("author")?.text()?.trim().orEmpty() }
            val pubRaw = item.selectFirst("pubDate")?.text()?.trim().orEmpty()
                .ifBlank { item.selectFirst("dc|date")?.text()?.trim().orEmpty() }
            val pubMs = parseDateMillis(pubRaw)

            ExtractedWebsiteItem(
                url = resolvedLink,
                title = title,
                summary = summary,
                fullContent = if (fullText.length >= 220) fullText else "",
                imageUrl = imageUrl,
                category = category,
                author = author,
                publishedAtText = formatDisplayDate(pubRaw, pubMs),
                publishedAtMs = pubMs,
                mediaUrl = mediaUrl,
                mediaType = mediaType,
                isDetailComplete = fullText.length >= 500
            )
        }.distinctBy { it.url }

        return ParsedFeedResult(
            feedTitle = cleanPlainText(feedTitle),
            feedDescription = cleanPlainText(feedDesc),
            siteLink = siteLink,
            items = items,
            categories = allCategories.toList().take(12)
        )
    }

    private fun parseAtom(doc: org.jsoup.nodes.Document, feedUrl: String): ParsedFeedResult {
        val feed = doc.selectFirst("feed")
        val feedTitle = feed?.selectFirst("> title")?.text()?.trim().orEmpty()
        val feedDesc = feed?.selectFirst("> subtitle")?.text()?.trim().orEmpty()
        val siteLink = feed?.select("> link")
            ?.firstOrNull { it.attr("rel").let { r -> r.isBlank() || r == "alternate" } }
            ?.attr("href")?.trim().orEmpty()
            .let { resolveSafeUrl(feedUrl, it) ?: UrlSecurityValidator.extractCanonicalBaseUrl(feedUrl) }

        val allCategories = linkedSetOf<String>()
        val items = doc.select("entry").mapNotNull { entry ->
            val title = cleanPlainText(entry.selectFirst("title")?.text().orEmpty())
            val linkEl = entry.select("link").firstOrNull {
                val rel = it.attr("rel")
                rel.isBlank() || rel == "alternate"
            } ?: entry.selectFirst("link")
            val rawLink = linkEl?.attr("href")?.trim().orEmpty()
            val resolvedLink = resolveSafeUrl(siteLink, rawLink) ?: return@mapNotNull null
            if (title.isBlank()) return@mapNotNull null

            val contentHtml = entry.selectFirst("content")?.text().orEmpty()
            val summaryHtml = entry.selectFirst("summary")?.text().orEmpty()
            val richHtml = if (contentHtml.length >= summaryHtml.length) contentHtml else summaryHtml
            val fullText = htmlToReadableParagraphs(richHtml)
            val summary = fullText.lineSequence().firstOrNull { it.isNotBlank() }?.take(280).orEmpty()

            val imageUrl = extractFeedImage(entry, richHtml, siteLink)
            val (mediaUrl, mediaType) = extractFeedMedia(entry, siteLink)

            val category = entry.selectFirst("category")?.let {
                it.attr("label").ifBlank { it.attr("term") }.trim()
            }.orEmpty().take(40)
            if (category.isNotBlank()) allCategories.add(category)

            val author = entry.selectFirst("author > name")?.text()?.trim().orEmpty()
            val pubRaw = entry.selectFirst("published")?.text()?.trim().orEmpty()
                .ifBlank { entry.selectFirst("updated")?.text()?.trim().orEmpty() }
            val pubMs = parseDateMillis(pubRaw)

            ExtractedWebsiteItem(
                url = resolvedLink,
                title = title,
                summary = summary,
                fullContent = if (fullText.length >= 220) fullText else "",
                imageUrl = imageUrl,
                category = category,
                author = author,
                publishedAtText = formatDisplayDate(pubRaw, pubMs),
                publishedAtMs = pubMs,
                mediaUrl = mediaUrl,
                mediaType = mediaType,
                isDetailComplete = fullText.length >= 500
            )
        }.distinctBy { it.url }

        return ParsedFeedResult(
            feedTitle = cleanPlainText(feedTitle),
            feedDescription = cleanPlainText(feedDesc),
            siteLink = siteLink,
            items = items,
            categories = allCategories.toList().take(12)
        )
    }

    private fun extractFeedImage(item: Element, htmlBody: String, baseUrl: String): String {
        val candidates = listOfNotNull(
            item.selectFirst("media|thumbnail")?.attr("url"),
            item.select("media|content").firstOrNull {
                val medium = it.attr("medium")
                val type = it.attr("type")
                medium.equals("image", true) || type.startsWith("image/", true)
            }?.attr("url"),
            item.selectFirst("enclosure[type^=image/]")?.attr("url"),
            item.selectFirst("itunes|image")?.attr("href"),
            item.selectFirst("image > url")?.text()
        )
        for (raw in candidates) {
            val resolved = resolveSafeUrl(baseUrl, raw)
            if (resolved != null) return resolved
        }
        if (htmlBody.contains("<img", ignoreCase = true)) {
            val imgSrc = Jsoup.parseBodyFragment(htmlBody, baseUrl)
                .selectFirst("img[src]")?.absUrl("src").orEmpty()
            val resolved = resolveSafeUrl(baseUrl, imgSrc)
            if (resolved != null) return resolved
        }
        return ""
    }

    private fun extractFeedMedia(item: Element, baseUrl: String): Pair<String, String> {
        val mediaNodes = item.select("enclosure, media|content, link[rel=enclosure]")
        for (node in mediaNodes) {
            val url = node.attr("url").ifBlank { node.attr("href") }.trim()
            val type = node.attr("type").lowercase(Locale.US)
            val resolved = resolveSafeUrl(baseUrl, url) ?: continue
            val lowerUrl = resolved.lowercase(Locale.US)
            when {
                type.startsWith("video/") || lowerUrl.endsWith(".mp4") || lowerUrl.endsWith(".m3u8") || lowerUrl.endsWith(".webm") ->
                    return resolved to "VIDEO"
                type.startsWith("audio/") || lowerUrl.endsWith(".mp3") || lowerUrl.endsWith(".m4a") || lowerUrl.endsWith(".ogg") ->
                    return resolved to "AUDIO"
            }
        }
        return "" to ""
    }

    private fun resolveSafeUrl(baseUrl: String, candidate: String?): String? {
        if (candidate.isNullOrBlank()) return null
        val resolved = runCatching {
            URI(baseUrl).resolve(candidate.trim()).toASCIIString()
        }.getOrNull() ?: return null
        return runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(resolved) }.getOrNull()
    }

    fun htmlToReadableParagraphs(html: String): String {
        if (html.isBlank()) return ""
        val doc = Jsoup.parseBodyFragment(html)
        doc.select("script, style, noscript, iframe, form").remove()
        val blocks = doc.select("p, li, h2, h3, blockquote")
            .map { it.text().trim() }
            .filter { it.length >= 12 }
        if (blocks.isNotEmpty()) {
            return blocks.distinct().joinToString("\n\n")
        }
        return doc.text().trim()
    }

    fun cleanPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        return Jsoup.parseBodyFragment(raw).text().replace(Regex("\\s+"), " ").trim()
    }

    fun parseDateMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val trimmed = raw.trim()
        runCatching { return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
        runCatching { return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, d MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US)
                sdf.isLenient = true
                val date = sdf.parse(trimmed)
                if (date != null) return date.time
            }
        }
        return 0L
    }

    fun formatDisplayDate(raw: String, epochMs: Long): String {
        if (epochMs > 0L) {
            return runCatching {
                SimpleDateFormat("yyyy/MM/dd", Locale.US).format(java.util.Date(epochMs))
            }.getOrDefault(raw.take(24))
        }
        return raw.trim().take(24)
    }
}
