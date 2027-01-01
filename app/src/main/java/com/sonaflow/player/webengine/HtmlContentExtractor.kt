package com.sonaflow.player.webengine

import com.sonaflow.player.extractor.YouTubeRepository
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.util.Locale

data class JsonLdExtraction(
    val schemaTypes: Set<String>,
    val items: List<ExtractedWebsiteItem>,
    val siteName: String = "",
    val siteDescription: String = ""
)

/**
 * Dynamic, template-free HTML5, Schema.org JSON-LD, OpenGraph, navigation, pagination,
 * and full content detail extractor built on Jsoup.
 */
object HtmlContentExtractor {

    private val PRICE_REGEX = Regex(
        """(?:\$|€|£|¥|USD|EUR|GBP|EGP|SAR|AED|ج\.م|ر\.س|د\.إ)\s?\d[\d,]*(?:\.\d{1,2})?|\d[\d,]*(?:\.\d{1,2})?\s?(?:\$|€|£|USD|EUR|EGP|SAR|AED|ج\.م|ر\.س|د\.إ)""",
        RegexOption.IGNORE_CASE
    )

    private val RATING_REGEX = Regex("""\b([0-9](?:\.[0-9])?)\s*(?:/\s*(?:5|10)|★|⭐)""")

    private val NAV_SKIP_KEYWORDS = listOf(
        "login", "signin", "sign-in", "signup", "sign-up", "register", "logout",
        "privacy", "terms", "cookie", "policy", "contact", "about", "careers",
        "cart", "checkout", "account", "profile", "settings", "help", "faq",
        "facebook.com", "twitter.com", "x.com", "instagram.com", "linkedin.com",
        "tiktok.com", "whatsapp.com", "telegram.me", "t.me",
        "تسجيل", "دخول", "حسابي", "سياسة", "الخصوصية", "اتصل بنا", "من نحن", "الشروط"
    )

    fun extractSiteIdentity(doc: Document, baseUrl: String): Triple<String, String, String> {
        val ogSiteName = doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.trim().orEmpty()
        val appName = doc.selectFirst("meta[name=application-name]")?.attr("content")?.trim().orEmpty()
        val rawTitle = doc.title().trim()
        val cleanTitle = rawTitle.substringBefore(" | ").substringBefore(" - ").substringBefore(" — ").trim()
        val hostFallback = runCatching { URI(baseUrl).host?.removePrefix("www.") ?: baseUrl }.getOrDefault(baseUrl)

        val name = listOf(ogSiteName, appName, cleanTitle, rawTitle, hostFallback)
            .firstOrNull { it.isNotBlank() && it.length <= 60 } ?: hostFallback

        val description = doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim().orEmpty()
            .ifBlank { doc.selectFirst("meta[name=description]")?.attr("content")?.trim().orEmpty() }
            .take(260)

        val faviconCandidate = doc.select(
            "link[rel=apple-touch-icon], link[rel='shortcut icon'], link[rel=icon], link[rel~=(?i)icon]"
        ).firstOrNull { it.attr("href").isNotBlank() }?.absUrl("href").orEmpty()
        val favicon = validateSafeUrl(faviconCandidate)
            ?: "${UrlSecurityValidator.extractCanonicalBaseUrl(baseUrl)}/favicon.ico"

        return Triple(name, description, favicon)
    }

    fun discoverFeedUrls(doc: Document, baseUrl: String): List<String> {
        val selectors = listOf(
            "link[rel=alternate][type*=rss]",
            "link[rel=alternate][type*=atom]",
            "link[rel=alternate][type='application/xml']",
            "a[href*='/feed']",
            "a[href*='rss.xml']",
            "a[href*='atom.xml']"
        )
        val urls = linkedSetOf<String>()
        for (sel in selectors) {
            doc.select(sel).forEach { el ->
                val abs = el.absUrl("href")
                validateSafeUrl(abs)?.let { urls.add(it) }
            }
        }
        return urls.toList().take(5)
    }

    fun discoverWordPressApiBase(doc: Document, baseUrl: String): String? {
        val wpLink = doc.selectFirst("link[rel='https://api.w.org/']")?.absUrl("href").orEmpty()
        val validated = validateSafeUrl(wpLink)
        if (validated != null) {
            return validated.trimEnd('/')
        }
        val generator = doc.selectFirst("meta[name=generator]")?.attr("content").orEmpty()
        if (generator.contains("WordPress", ignoreCase = true)) {
            return "${UrlSecurityValidator.extractCanonicalBaseUrl(baseUrl)}/wp-json"
        }
        return null
    }

    fun extractJsonLd(doc: Document, baseUrl: String): JsonLdExtraction {
        val schemaTypes = linkedSetOf<String>()
        val extractedItems = mutableListOf<ExtractedWebsiteItem>()
        var siteName = ""
        var siteDescription = ""

        val scripts = doc.select("script[type=application/ld+json]")
        for (script in scripts) {
            val raw = script.data().trim()
            if (raw.isBlank()) continue
            val nodes = parseJsonLdNodes(raw)
            for (obj in nodes) {
                collectJsonLdNode(obj, baseUrl, schemaTypes, extractedItems) { name, desc ->
                    if (siteName.isBlank() && name.isNotBlank()) siteName = name
                    if (siteDescription.isBlank() && desc.isNotBlank()) siteDescription = desc
                }
            }
        }

        return JsonLdExtraction(
            schemaTypes = schemaTypes,
            items = extractedItems.distinctBy { it.url },
            siteName = siteName,
            siteDescription = siteDescription
        )
    }

    private fun parseJsonLdNodes(raw: String): List<JSONObject> {
        val results = mutableListOf<JSONObject>()
        runCatching {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { expandGraph(it, results) }
                }
            } else if (trimmed.startsWith("{")) {
                expandGraph(JSONObject(trimmed), results)
            }
        }
        return results
    }

    private fun expandGraph(obj: JSONObject, out: MutableList<JSONObject>) {
        out.add(obj)
        val graph = obj.optJSONArray("@graph")
        if (graph != null) {
            for (i in 0 until graph.length()) {
                graph.optJSONObject(i)?.let { out.add(it) }
            }
        }
    }

    private fun collectJsonLdNode(
        obj: JSONObject,
        baseUrl: String,
        typesOut: MutableSet<String>,
        itemsOut: MutableList<ExtractedWebsiteItem>,
        onSiteInfo: (String, String) -> Unit
    ) {
        val rawTypes = extractTypeStrings(obj)
        typesOut.addAll(rawTypes)

        if (rawTypes.any { it.equals("WebSite", true) || it.equals("Organization", true) }) {
            onSiteInfo(obj.optString("name").trim(), obj.optString("description").trim())
        }

        if (rawTypes.any { it.equals("ItemList", true) || it.equals("CollectionPage", true) }) {
            val elements = obj.optJSONArray("itemListElement")
            if (elements != null) {
                for (i in 0 until elements.length()) {
                    val elem = elements.optJSONObject(i) ?: continue
                    val nested = elem.optJSONObject("item") ?: elem
                    jsonLdObjectToItem(nested, baseUrl)?.let { itemsOut.add(it) }
                }
            }
        }

        val itemCapable = rawTypes.any { t ->
            t.equals("NewsArticle", true) ||
                t.equals("Article", true) ||
                t.equals("BlogPosting", true) ||
                t.equals("Product", true) ||
                t.equals("Movie", true) ||
                t.equals("TVSeries", true) ||
                t.equals("TVEpisode", true) ||
                t.equals("VideoObject", true) ||
                t.equals("Course", true) ||
                t.equals("LearningResource", true) ||
                t.equals("TechArticle", true) ||
                t.equals("PodcastEpisode", true) ||
                t.equals("Recipe", true)
        }
        if (itemCapable) {
            jsonLdObjectToItem(obj, baseUrl)?.let { itemsOut.add(it) }
        }
    }

    private fun jsonLdObjectToItem(obj: JSONObject, baseUrl: String): ExtractedWebsiteItem? {
        val title = obj.optString("headline").trim()
            .ifBlank { obj.optString("name").trim() }
        if (title.length < 3) return null

        val rawUrl = obj.optString("url").trim()
            .ifBlank { obj.optString("@id").trim().takeIf { it.startsWith("http") }.orEmpty() }
            .ifBlank {
                obj.optJSONObject("mainEntityOfPage")?.optString("@id").orEmpty()
                    .ifBlank { obj.optString("mainEntityOfPage").takeIf { it.startsWith("http") }.orEmpty() }
            }
        val resolvedUrl = resolveAbsoluteSafeUrl(baseUrl, rawUrl) ?: baseUrl

        val summary = obj.optString("description").trim()
            .ifBlank { obj.optString("abstract").trim() }
            .take(300)
        val articleBody = obj.optString("articleBody").trim()
        val imageUrl = extractJsonLdImage(obj, baseUrl)
        val author = extractJsonLdAuthor(obj)
        val category = obj.optString("articleSection").trim()
            .ifBlank { obj.optString("genre").trim() }
            .ifBlank { obj.optString("category").trim() }
            .take(40)

        val dateRaw = obj.optString("datePublished").trim()
            .ifBlank { obj.optString("uploadDate").trim() }
            .ifBlank { obj.optString("dateModified").trim() }
        val pubMs = RssAtomParser.parseDateMillis(dateRaw)

        val priceText = extractJsonLdPrice(obj)
        val ratingText = extractJsonLdRating(obj)
        val durationText = formatIsoDuration(obj.optString("duration").trim())

        val (mediaUrl, mediaType) = extractJsonLdMedia(obj, baseUrl)

        return ExtractedWebsiteItem(
            url = resolvedUrl,
            title = RssAtomParser.cleanPlainText(title),
            summary = RssAtomParser.cleanPlainText(summary),
            fullContent = if (articleBody.length >= 200) RssAtomParser.cleanPlainText(articleBody) else "",
            imageUrl = imageUrl,
            category = category,
            author = author,
            publishedAtText = RssAtomParser.formatDisplayDate(dateRaw, pubMs),
            publishedAtMs = pubMs,
            priceText = priceText,
            ratingText = ratingText,
            durationText = durationText,
            mediaUrl = mediaUrl,
            mediaType = mediaType,
            isDetailComplete = articleBody.length >= 400
        )
    }

    private fun extractJsonLdImage(obj: JSONObject, baseUrl: String): String {
        val raw = when (val img = obj.opt("image") ?: obj.opt("thumbnailUrl")) {
            is String -> img
            is JSONObject -> img.optString("url").ifBlank { img.optString("contentUrl") }
            is JSONArray -> {
                var found = ""
                for (i in 0 until img.length()) {
                    val el = img.opt(i)
                    found = when (el) {
                        is String -> el
                        is JSONObject -> el.optString("url").ifBlank { el.optString("contentUrl") }
                        else -> ""
                    }
                    if (found.isNotBlank()) break
                }
                found
            }
            else -> ""
        }
        return resolveAbsoluteSafeUrl(baseUrl, raw).orEmpty()
    }

    private fun extractJsonLdAuthor(obj: JSONObject): String {
        return when (val a = obj.opt("author") ?: obj.opt("creator") ?: obj.opt("brand")) {
            is String -> a.trim()
            is JSONObject -> a.optString("name").trim()
            is JSONArray -> a.optJSONObject(0)?.optString("name")?.trim() ?: a.optString(0).trim()
            else -> ""
        }
    }

    private fun extractJsonLdPrice(obj: JSONObject): String {
        val offers = obj.opt("offers")
        val offerObj = when (offers) {
            is JSONObject -> offers
            is JSONArray -> offers.optJSONObject(0)
            else -> null
        } ?: return ""
        val price = offerObj.optString("price").trim()
            .ifBlank { offerObj.optString("lowPrice").trim() }
        if (price.isBlank()) return ""
        val currency = offerObj.optString("priceCurrency").trim()
        return if (currency.isNotBlank()) "$price $currency" else price
    }

    private fun extractJsonLdRating(obj: JSONObject): String {
        val agg = obj.optJSONObject("aggregateRating") ?: return ""
        val value = agg.optString("ratingValue").trim()
        if (value.isBlank()) return ""
        val best = agg.optString("bestRating").trim().ifBlank { "5" }
        return "★ $value/$best"
    }

    private fun extractJsonLdMedia(obj: JSONObject, baseUrl: String): Pair<String, String> {
        val contentUrl = obj.optString("contentUrl").trim()
        val resolvedContent = resolveAbsoluteSafeUrl(baseUrl, contentUrl)
        if (resolvedContent != null) {
            val lower = resolvedContent.lowercase(Locale.US)
            if (lower.contains(".mp4") || lower.contains(".m3u8") || lower.contains(".webm")) {
                return resolvedContent to "VIDEO"
            }
            if (lower.contains(".mp3") || lower.contains(".m4a") || lower.contains(".ogg")) {
                return resolvedContent to "AUDIO"
            }
        }
        val embedUrl = obj.optString("embedUrl").trim()
        if (YouTubeRepository.extractVideoId(embedUrl) != null) {
            return embedUrl to "YOUTUBE"
        }
        return "" to ""
    }

    private fun extractTypeStrings(obj: JSONObject): List<String> {
        return when (val t = obj.opt("@type")) {
            is String -> listOf(t.trim()).filter { it.isNotBlank() }
            is JSONArray -> buildList {
                for (i in 0 until t.length()) {
                    val s = t.optString(i).trim()
                    if (s.isNotBlank()) add(s)
                }
            }
            else -> emptyList()
        }
    }

    fun extractNavigationCategories(doc: Document, baseUrl: String): List<WebsiteCategoryLink> {
        val categories = linkedMapOf<String, WebsiteCategoryLink>()
        val navAnchors = doc.select(
            "header nav a[href], nav a[href], [role=navigation] a[href], .menu a[href], .navbar a[href], .categories a[href]"
        )
        for (a in navAnchors) {
            val label = a.text().replace(Regex("\\s+"), " ").trim()
            if (label.length !in 2..34) continue
            val absUrl = a.absUrl("href").trim()
            if (absUrl.isBlank() || absUrl.contains("#")) continue
            val safeUrl = validateSafeUrl(absUrl) ?: continue
            if (!UrlSecurityValidator.isSameOriginOrSubdomain(baseUrl, safeUrl)) continue

            val canonicalTarget = safeUrl.trimEnd('/')
            val canonicalBase = baseUrl.trimEnd('/')
            if (canonicalTarget.equals(canonicalBase, ignoreCase = true)) continue

            val lowerCheck = "$label $safeUrl".lowercase(Locale.US)
            if (NAV_SKIP_KEYWORDS.any { lowerCheck.contains(it) }) continue

            if (!categories.containsKey(canonicalTarget) && categories.values.none { it.name.equals(label, true) }) {
                categories[canonicalTarget] = WebsiteCategoryLink(name = label, url = safeUrl)
            }
            if (categories.size >= 12) break
        }
        return categories.values.toList()
    }

    /**
     * Generic semantic & card-cluster extractor that adapts to unknown layouts:
     * 1. Semantic <article> and microdata [itemscope] blocks
     * 2. Structural repeated card containers inside <main> / <section> / <ul>
     * 3. Content heading-links inside <main>
     */
    fun extractSemanticItems(doc: Document, baseUrl: String, defaultCategory: String = ""): List<ExtractedWebsiteItem> {
        val results = linkedMapOf<String, ExtractedWebsiteItem>()

        // Tier 1: Explicit semantic articles & schema microdata containers
        val semanticBlocks = doc.select("article, [itemscope][itemtype*=schema.org]")
        for (block in semanticBlocks) {
            extractCardItem(block, baseUrl, defaultCategory)?.let { item ->
                results.putIfAbsent(item.url, item)
            }
            if (results.size >= 40) break
        }

        // Tier 2: Structural card elements inside main content area
        val contentRoot = doc.selectFirst("main, [role=main], #main, #content, .content") ?: doc.body()
        if (results.size < 14 && contentRoot != null) {
            val candidateCards = contentRoot.select(
                "li:has(a[href]), div:has(> a[href] img), div:has(> h2 a[href]), div:has(> h3 a[href]), section:has(h2 a[href])"
            )
            for (card in candidateCards) {
                // Skip giant wrapper containers that hold multiple sub-articles
                if (card.select("a[href]").size > 8) continue
                if (card.parents().any { it.tagName() in setOf("nav", "header", "footer") }) continue
                extractCardItem(card, baseUrl, defaultCategory)?.let { item ->
                    results.putIfAbsent(item.url, item)
                }
                if (results.size >= 40) break
            }
        }

        // Tier 3: Notable heading links inside main body (for clean list portals, wikis, docs)
        if (results.size < 10 && contentRoot != null) {
            val headingLinks = contentRoot.select("h1 a[href], h2 a[href], h3 a[href], h4 a[href], .titleline a[href]")
            for (a in headingLinks) {
                if (a.parents().any { it.tagName() in setOf("nav", "header", "footer") }) continue
                val title = a.text().replace(Regex("\\s+"), " ").trim()
                if (title.length < 6 || title.length > 200) continue
                val absUrl = validateSafeUrl(a.absUrl("href")) ?: continue
                if (absUrl.trimEnd('/').equals(baseUrl.trimEnd('/'), true)) continue
                val lowerUrl = absUrl.lowercase(Locale.US)
                if (NAV_SKIP_KEYWORDS.any { lowerUrl.contains(it) }) continue

                val parent = a.parent()?.parent() ?: a.parent()
                val summary = parent?.selectFirst("p")?.text()?.trim().orEmpty().take(260)
                val img = parent?.let { extractBestImageFromElement(it, baseUrl) }.orEmpty()
                results.putIfAbsent(
                    absUrl,
                    ExtractedWebsiteItem(
                        url = absUrl,
                        title = title,
                        summary = summary,
                        imageUrl = img,
                        category = defaultCategory
                    )
                )
                if (results.size >= 40) break
            }
        }

        return results.values.toList()
    }

    private fun extractCardItem(
        container: Element,
        baseUrl: String,
        defaultCategory: String
    ): ExtractedWebsiteItem? {
        val primaryLink = container.selectFirst("h1 a[href], h2 a[href], h3 a[href], h4 a[href], a[itemprop=url], a[href]")
            ?: return null
        val absUrl = validateSafeUrl(primaryLink.absUrl("href")) ?: return null
        if (absUrl.contains("#") && absUrl.substringBefore("#").trimEnd('/').equals(baseUrl.trimEnd('/'), true)) {
            return null
        }
        val lowerUrl = absUrl.lowercase(Locale.US)
        if (NAV_SKIP_KEYWORDS.any { lowerUrl.contains(it) }) return null

        val headingText = container.selectFirst("h1, h2, h3, h4, [itemprop=name], [itemprop=headline]")
            ?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val linkText = primaryLink.text().replace(Regex("\\s+"), " ").trim()
            .ifBlank { primaryLink.attr("title").trim() }
            .ifBlank { container.selectFirst("img[alt]")?.attr("alt")?.trim().orEmpty() }

        val title = if (headingText.length >= 4) headingText else linkText
        if (title.length < 4 || title.length > 220) return null

        val summary = container.select("p, [itemprop=description], .excerpt, .summary, .desc")
            .map { it.text().replace(Regex("\\s+"), " ").trim() }
            .firstOrNull { it.length >= 16 && !it.equals(title, ignoreCase = true) }
            .orEmpty()
            .take(280)

        val imageUrl = extractBestImageFromElement(container, baseUrl)
        val fullContainerText = container.text()
        val priceText = PRICE_REGEX.find(fullContainerText)?.value?.trim().orEmpty()
        val ratingMatch = RATING_REGEX.find(fullContainerText)?.groupValues?.getOrNull(1)
        val ratingText = if (!ratingMatch.isNullOrBlank()) "★ $ratingMatch" else ""

        val timeEl = container.selectFirst("time")
        val dateRaw = timeEl?.attr("datetime")?.trim().orEmpty().ifBlank { timeEl?.text()?.trim().orEmpty() }
        val pubMs = RssAtomParser.parseDateMillis(dateRaw)

        val category = container.selectFirst("[rel=category], [rel=tag], .category, .badge, .tag")
            ?.text()?.trim()?.take(36).orEmpty()
            .ifBlank { defaultCategory }

        val author = container.selectFirst("[rel=author], [itemprop=author], .author, .byline")
            ?.text()?.trim()?.take(50).orEmpty()

        val (mediaUrl, mediaType) = extractDirectMediaFromElement(container, baseUrl)

        return ExtractedWebsiteItem(
            url = absUrl,
            title = title,
            summary = summary,
            imageUrl = imageUrl,
            category = category,
            author = author,
            publishedAtText = RssAtomParser.formatDisplayDate(dateRaw, pubMs),
            publishedAtMs = pubMs,
            priceText = priceText,
            ratingText = ratingText,
            mediaUrl = mediaUrl,
            mediaType = mediaType
        )
    }

    fun extractPaginationNextUrl(doc: Document, currentUrl: String): String? {
        val candidates = listOfNotNull(
            doc.selectFirst("link[rel=next]")?.absUrl("href"),
            doc.selectFirst("a[rel=next]")?.absUrl("href"),
            doc.selectFirst("a.next[href], .pagination a:matches((?i)^(next|التالي|المزيد|»|›)$)")?.absUrl("href")
        )
        for (c in candidates) {
            val safe = validateSafeUrl(c) ?: continue
            if (UrlSecurityValidator.isSameOriginOrSubdomain(currentUrl, safe) &&
                !safe.trimEnd('/').equals(currentUrl.trimEnd('/'), true)
            ) {
                return safe
            }
        }
        return null
    }

    fun looksLikePureJsSpaShell(doc: Document, extractedItemCount: Int): Boolean {
        if (extractedItemCount >= 3) return false
        val bodyTextLen = doc.body()?.text()?.trim()?.length ?: 0
        val scriptCount = doc.select("script").size
        val hasSpaRoot = doc.selectFirst("#root, #app, #__next, #__nuxt, app-root") != null
        return bodyTextLen < 350 && (hasSpaRoot || scriptCount >= 4)
    }

    fun extractDetailPage(html: String, pageUrl: String): WebsiteDetailResult {
        val doc = Jsoup.parse(html, pageUrl)
        val jsonLd = extractJsonLd(doc, pageUrl)
        val firstLd = jsonLd.items.firstOrNull()

        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim().orEmpty()
            .ifBlank { doc.selectFirst("h1")?.text()?.trim().orEmpty() }
            .ifBlank { firstLd?.title.orEmpty() }
            .ifBlank { doc.title().trim() }

        val ogImage = validateSafeUrl(doc.selectFirst("meta[property=og:image]")?.absUrl("content"))
            ?: firstLd?.imageUrl?.takeIf { it.isNotBlank() }

        val author = doc.selectFirst("meta[name=author]")?.attr("content")?.trim().orEmpty()
            .ifBlank { firstLd?.author.orEmpty() }
            .ifBlank { doc.selectFirst("[rel=author], [itemprop=author], .author")?.text()?.trim().orEmpty() }
            .take(60)

        val dateRaw = doc.selectFirst("meta[property='article:published_time']")?.attr("content")?.trim().orEmpty()
            .ifBlank { doc.selectFirst("time")?.attr("datetime")?.trim().orEmpty() }
            .ifBlank { firstLd?.publishedAtText.orEmpty() }
        val pubMs = RssAtomParser.parseDateMillis(dateRaw)

        val category = doc.selectFirst("meta[property='article:section']")?.attr("content")?.trim().orEmpty()
            .ifBlank { firstLd?.category.orEmpty() }
            .take(40)

        val (mediaUrl, mediaType) = extractDirectMediaFromElement(doc, pageUrl).let { direct ->
            if (direct.first.isNotBlank()) direct else (firstLd?.mediaUrl.orEmpty() to firstLd?.mediaType.orEmpty())
        }

        // Clean a copy for readable article body extraction
        val bodyDoc = doc.clone()
        bodyDoc.select("script, style, noscript, nav, header, footer, aside, form, .comments, #comments, .cookie, .modal, .sidebar").remove()
        val mainContainer = bodyDoc.selectFirst("article, [itemprop=articleBody], main, [role=main], .post-content, .entry-content, .article-content")
            ?: bodyDoc.body()

        val galleryImages = linkedSetOf<String>()
        if (!ogImage.isNullOrBlank()) galleryImages.add(ogImage)
        if (mainContainer != null) {
            for (img in mainContainer.select("img")) {
                val src = extractSingleImageUrl(img, pageUrl)
                if (src.isNotBlank() && !src.contains("avatar", true) && !src.contains("icon", true)) {
                    galleryImages.add(src)
                }
                if (galleryImages.size >= 6) break
            }
        }

        val paragraphs = mutableListOf<String>()
        if (!firstLd?.fullContent.isNullOrBlank() && firstLd!!.fullContent.length > 260) {
            paragraphs.addAll(firstLd.fullContent.split("\n\n").map { it.trim() }.filter { it.length >= 20 })
        }
        if (paragraphs.size < 2 && mainContainer != null) {
            for (el in mainContainer.select("p, h2, h3, li, blockquote")) {
                val text = el.text().replace(Regex("\\s+"), " ").trim()
                if (text.length >= 24 && !paragraphs.contains(text)) {
                    paragraphs.add(text)
                }
                if (paragraphs.size >= 45) break
            }
        }
        if (paragraphs.isEmpty()) {
            val metaDesc = doc.selectFirst("meta[property=og:description], meta[name=description]")
                ?.attr("content")?.trim().orEmpty()
            if (metaDesc.isNotBlank()) paragraphs.add(metaDesc)
        }

        val pageText = mainContainer?.text().orEmpty()
        val priceText = firstLd?.priceText?.takeIf { it.isNotBlank() }
            ?: PRICE_REGEX.find(pageText)?.value?.trim().orEmpty()
        val ratingText = firstLd?.ratingText?.takeIf { it.isNotBlank() }
            ?: RATING_REGEX.find(pageText)?.groupValues?.getOrNull(1)?.let { "★ $it" }.orEmpty()
        val durationText = firstLd?.durationText.orEmpty()

        // Extract related internal content links for in-app navigation
        val related = linkedMapOf<String, WebsiteRelatedLink>()
        val baseUrl = UrlSecurityValidator.extractCanonicalBaseUrl(pageUrl)
        for (a in doc.select("main a[href], article a[href], aside a[href], .related a[href]")) {
            val linkTitle = a.text().replace(Regex("\\s+"), " ").trim()
            if (linkTitle.length !in 10..140) continue
            val abs = validateSafeUrl(a.absUrl("href")) ?: continue
            if (!UrlSecurityValidator.isSameOriginOrSubdomain(baseUrl, abs)) continue
            if (abs.trimEnd('/').equals(pageUrl.trimEnd('/'), true)) continue
            if (abs.contains("#")) continue
            val lower = abs.lowercase(Locale.US)
            if (NAV_SKIP_KEYWORDS.any { lower.contains(it) }) continue
            related.putIfAbsent(abs, WebsiteRelatedLink(title = linkTitle, url = abs))
            if (related.size >= 10) break
        }

        return WebsiteDetailResult(
            url = pageUrl,
            title = title,
            bodyParagraphs = paragraphs,
            heroImageUrl = galleryImages.firstOrNull().orEmpty(),
            galleryImages = galleryImages.toList(),
            author = author,
            publishedAtText = RssAtomParser.formatDisplayDate(dateRaw, pubMs),
            category = category,
            priceText = priceText,
            ratingText = ratingText,
            durationText = durationText,
            mediaUrl = mediaUrl,
            mediaType = mediaType,
            relatedLinks = related.values.toList()
        )
    }

    private fun extractDirectMediaFromElement(root: Element, baseUrl: String): Pair<String, String> {
        // 1. Open HTML5 <video> / <source> direct streams
        root.select("video[src], video source[src]").forEach { el ->
            val src = validateSafeUrl(el.absUrl("src")) ?: return@forEach
            val type = el.attr("type").lowercase(Locale.US)
            val lower = src.lowercase(Locale.US)
            if (type.startsWith("video/") || type.contains("mpegurl") ||
                lower.contains(".mp4") || lower.contains(".m3u8") || lower.contains(".webm")
            ) {
                return src to "VIDEO"
            }
        }
        // 2. Open HTML5 <audio> / <source> direct streams
        root.select("audio[src], audio source[src]").forEach { el ->
            val src = validateSafeUrl(el.absUrl("src")) ?: return@forEach
            val type = el.attr("type").lowercase(Locale.US)
            val lower = src.lowercase(Locale.US)
            if (type.startsWith("audio/") || lower.contains(".mp3") || lower.contains(".m4a") || lower.contains(".ogg")) {
                return src to "AUDIO"
            }
        }
        // 3. Official YouTube embeds (played via SonaFlow's existing YouTube ExoPlayer)
        root.select("iframe[src]").forEach { iframe ->
            val src = iframe.absUrl("src")
            if (YouTubeRepository.extractVideoId(src) != null) {
                return src to "YOUTUBE"
            }
        }
        return "" to ""
    }

    private fun extractBestImageFromElement(el: Element, baseUrl: String): String {
        val imgs = el.select("img")
        for (img in imgs) {
            val url = extractSingleImageUrl(img, baseUrl)
            if (url.isNotBlank()) return url
        }
        return ""
    }

    private fun extractSingleImageUrl(img: Element, baseUrl: String): String {
        val candidates = listOf(
            img.attr("data-src"),
            img.attr("data-lazy-src"),
            img.attr("data-original"),
            img.attr("srcset").substringBefore(",").trim().substringBefore(" "),
            img.attr("src")
        )
        for (raw in candidates) {
            if (raw.isBlank() || raw.startsWith("data:", true) || raw.endsWith(".svg", true)) continue
            val resolved = resolveAbsoluteSafeUrl(baseUrl, raw)
            if (resolved != null) return resolved
        }
        return ""
    }

    private fun resolveAbsoluteSafeUrl(baseUrl: String, candidate: String?): String? {
        if (candidate.isNullOrBlank()) return null
        val resolved = runCatching { URI(baseUrl).resolve(candidate.trim()).toASCIIString() }.getOrNull()
            ?: return null
        return validateSafeUrl(resolved)
    }

    private fun validateSafeUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(url) }.getOrNull()
    }

    private fun formatIsoDuration(iso: String): String {
        if (!iso.startsWith("PT", ignoreCase = true)) return iso.take(20)
        val hours = Regex("""(\d+)H""", RegexOption.IGNORE_CASE).find(iso)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val mins = Regex("""(\d+)M""", RegexOption.IGNORE_CASE).find(iso)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val secs = Regex("""(\d+)S""", RegexOption.IGNORE_CASE).find(iso)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return when {
            hours > 0 -> String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
            mins > 0 || secs > 0 -> String.format(Locale.US, "%d:%02d", mins, secs)
            else -> ""
        }
    }
}
