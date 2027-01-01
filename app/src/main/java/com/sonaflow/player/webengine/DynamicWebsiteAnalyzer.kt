package com.sonaflow.player.webengine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.Locale

/**
 * General-purpose Dynamic Website Analysis & Content Extraction Engine.
 * Adapts automatically across official APIs (WordPress REST), RSS/Atom feeds,
 * Schema.org JSON-LD, OpenGraph, and permitted semantic HTML without hardcoded site templates.
 */
class DynamicWebsiteAnalyzer(
    val httpClient: SafeWebHttpClient = SafeWebHttpClient()
) {

    suspend fun analyzeWebsite(
        rawUrl: String,
        onStage: (suspend (String) -> Unit)? = null
    ): WebsiteAnalysisResult = withContext(Dispatchers.IO) {
        onStage?.invoke("جاري التحقق من أمان الرابط وحماية SSRF...")
        val validatedUrl = UrlSecurityValidator.normalizeAndValidateSyntax(rawUrl)

        onStage?.invoke("جاري فحص سياسة robots.txt للموقع...")
        val robotsPolicy = httpClient.robotsChecker.getPolicyForUrl(validatedUrl)
        val allowedByRobots = httpClient.robotsChecker.isUrlAllowed(validatedUrl)
        if (!allowedByRobots) {
            throw AccessRestrictedException("يمنع ملف robots.txt الخاص بالموقع الفهرسة التلقائية لهذا الرابط")
        }

        onStage?.invoke("جاري الاتصال بالموقع وتحليل بنيته...")
        val response = httpClient.fetchText(validatedUrl, checkRobots = false)
        val accessCheck = AccessRestrictionDetector.inspect(
            requestedUrl = validatedUrl,
            finalUrl = response.finalUrl,
            statusCode = response.statusCode,
            body = response.body
        )
        if (!accessCheck.isAllowed) {
            if (accessCheck.isRestricted) {
                throw AccessRestrictedException(accessCheck.reason ?: "الموقع محمي بقيود وصول")
            } else {
                throw IllegalStateException(accessCheck.reason ?: "تعذر قراءة الموقع")
            }
        }

        val finalUrl = response.finalUrl
        val canonicalBase = UrlSecurityValidator.extractCanonicalBaseUrl(finalUrl)

        // Direct RSS/Atom feed submitted directly by the user
        if (RssAtomParser.looksLikeFeed(response.contentType, response.body)) {
            onStage?.invoke("تم اكتشاف خلاصة RSS/Atom — جاري استخراج المحتوى...")
            val parsedFeed = RssAtomParser.parse(response.body, finalUrl)
            val categories = parsedFeed.categories.map { WebsiteCategoryLink(it, finalUrl) }
            val contentType = WebsiteTypeClassifier.classify(
                url = finalUrl,
                siteName = parsedFeed.feedTitle,
                description = parsedFeed.feedDescription,
                ogType = "article",
                schemaTypes = emptySet(),
                categories = categories,
                items = parsedFeed.items
            )
            return@withContext WebsiteAnalysisResult(
                name = parsedFeed.feedTitle.ifBlank { canonicalBase.removePrefix("https://").removePrefix("http://") },
                inputUrl = finalUrl,
                canonicalBaseUrl = canonicalBase,
                faviconUrl = "$canonicalBase/favicon.ico",
                description = parsedFeed.feedDescription,
                contentType = contentType,
                extractionStrategy = ExtractionStrategy.RSS_ATOM,
                categories = categories,
                items = parsedFeed.items,
                feedUrl = finalUrl,
                robotsAllowed = true
            )
        }

        // Standard HTML website analysis
        val doc = Jsoup.parse(response.body, finalUrl)
        val (siteName, siteDesc, faviconUrl) = HtmlContentExtractor.extractSiteIdentity(doc, finalUrl)
        val ogType = doc.selectFirst("meta[property=og:type]")?.attr("content").orEmpty()
        val jsonLd = HtmlContentExtractor.extractJsonLd(doc, finalUrl)
        val navCategories = HtmlContentExtractor.extractNavigationCategories(doc, finalUrl).toMutableList()
        val discoveredFeeds = HtmlContentExtractor.discoverFeedUrls(doc, finalUrl)
        val wpApiBase = HtmlContentExtractor.discoverWordPressApiBase(doc, finalUrl)
        var nextPageUrl = HtmlContentExtractor.extractPaginationNextUrl(doc, finalUrl)

        val mergedItems = linkedMapOf<String, ExtractedWebsiteItem>()
        val usedStrategies = mutableSetOf<ExtractionStrategy>()
        var activeFeedUrl: String? = null
        var activeApiBase: String? = null

        // Strategy 1: Public WordPress REST API (official structured JSON API)
        if (wpApiBase != null) {
            onStage?.invoke("تم اكتشاف WordPress REST API — جاري جلب التصنيفات والمحتوى...")
            val wpResult = runCatching { fetchWordPressApi(wpApiBase, page = 1) }.getOrNull()
            if (wpResult != null && wpResult.items.isNotEmpty()) {
                activeApiBase = wpApiBase
                usedStrategies.add(ExtractionStrategy.WORDPRESS_API)
                wpResult.items.forEach { mergeItem(mergedItems, it) }
                if (wpResult.categories.isNotEmpty()) {
                    navCategories.addAll(0, wpResult.categories)
                }
                if (wpResult.hasNextPage) {
                    nextPageUrl = "$wpApiBase/wp/v2/posts?_embed&per_page=20&page=2"
                }
            }
        }

        // Strategy 2: RSS / Atom feed discovery
        val candidateFeeds = buildList {
            addAll(discoveredFeeds)
            if (isEmpty() && activeApiBase == null) {
                add("$canonicalBase/feed")
                add("$canonicalBase/rss.xml")
            }
        }.distinct().take(3)

        for (feedCandidate in candidateFeeds) {
            if (mergedItems.size >= 25) break
            onStage?.invoke("جاري فحص خلاصة RSS/Atom للموقع...")
            val parsedFeed = runCatching {
                val feedResp = httpClient.fetchText(feedCandidate, checkRobots = true)
                if (feedResp.statusCode in 200..299 && RssAtomParser.looksLikeFeed(feedResp.contentType, feedResp.body)) {
                    RssAtomParser.parse(feedResp.body, feedResp.finalUrl)
                } else null
            }.getOrNull()

            if (parsedFeed != null && parsedFeed.items.isNotEmpty()) {
                activeFeedUrl = feedCandidate
                usedStrategies.add(ExtractionStrategy.RSS_ATOM)
                parsedFeed.items.forEach { mergeItem(mergedItems, it) }
                parsedFeed.categories.forEach { catName ->
                    if (navCategories.none { it.name.equals(catName, true) }) {
                        navCategories.add(WebsiteCategoryLink(catName, feedCandidate))
                    }
                }
                break
            }
        }

        // Strategy 3: Schema.org JSON-LD structured items
        if (jsonLd.items.isNotEmpty()) {
            usedStrategies.add(ExtractionStrategy.JSON_LD)
            jsonLd.items.forEach { mergeItem(mergedItems, it) }
        }

        // Strategy 4: Adaptive semantic HTML extraction from the landing page
        onStage?.invoke("جاري تحليل هيكل الصفحة واستخراج العناصر...")
        val semanticItems = HtmlContentExtractor.extractSemanticItems(doc, finalUrl)
        if (semanticItems.isNotEmpty()) {
            usedStrategies.add(ExtractionStrategy.SEMANTIC_HTML)
            semanticItems.forEach { mergeItem(mergedItems, it) }
        }

        // Strategy 5: Bounded polite enrichment from up to 2 discovered internal category pages if sparse
        if (mergedItems.size < 8 && navCategories.isNotEmpty()) {
            onStage?.invoke("جاري استكشاف الأقسام الداخلية للموقع...")
            val crawlTargets = navCategories
                .filter { !it.url.equals(activeFeedUrl, true) && UrlSecurityValidator.isSameOriginOrSubdomain(canonicalBase, it.url) }
                .take(2)
            for (cat in crawlTargets) {
                runCatching {
                    val catResp = httpClient.fetchText(cat.url, checkRobots = true)
                    val catCheck = AccessRestrictionDetector.inspect(cat.url, catResp.finalUrl, catResp.statusCode, catResp.body)
                    if (catCheck.isAllowed) {
                        val catDoc = Jsoup.parse(catResp.body, catResp.finalUrl)
                        HtmlContentExtractor.extractJsonLd(catDoc, catResp.finalUrl).items.forEach {
                            mergeItem(mergedItems, it.copy(category = it.category.ifBlank { cat.name }))
                        }
                        HtmlContentExtractor.extractSemanticItems(catDoc, catResp.finalUrl, defaultCategory = cat.name).forEach {
                            mergeItem(mergedItems, it)
                        }
                    }
                }
            }
        }

        val normalizedLanding = finalUrl.trimEnd('/')
        val allExtracted = mergedItems.values.toList()
        val withoutSelf = allExtracted.filter { !it.url.trimEnd('/').equals(normalizedLanding, ignoreCase = true) }
        val finalItems = (if (withoutSelf.isNotEmpty()) withoutSelf else allExtracted).take(80)
        val distinctCategories = navCategories
            .distinctBy { it.name.lowercase(Locale.US) }
            .take(12)

        val strategy = when {
            usedStrategies.size > 1 -> ExtractionStrategy.HYBRID
            usedStrategies.size == 1 -> usedStrategies.first()
            else -> ExtractionStrategy.SEMANTIC_HTML
        }

        val effectiveName = jsonLd.siteName.ifBlank { siteName }
        val effectiveDesc = siteDesc.ifBlank { jsonLd.siteDescription }
        val contentType = WebsiteTypeClassifier.classify(
            url = finalUrl,
            siteName = effectiveName,
            description = effectiveDesc,
            ogType = ogType,
            schemaTypes = jsonLd.schemaTypes,
            categories = distinctCategories,
            items = finalItems
        )

        val warning = when {
            finalItems.isEmpty() && HtmlContentExtractor.looksLikePureJsSpaShell(doc, 0) ->
                "يعتمد هذا الموقع على JavaScript بالكامل بدون خلاصة RSS أو بيانات منظمة — تم حفظ الموقع ويمكن فتح صفحاته عند توفر محتوى ثابت"
            finalItems.isEmpty() ->
                "تم الاتصال بالموقع بنجاح ولكن لم يتم العثور على عناصر محتوى واضحة في الصفحة الرئيسية"
            else -> null
        }

        WebsiteAnalysisResult(
            name = effectiveName,
            inputUrl = finalUrl,
            canonicalBaseUrl = canonicalBase,
            faviconUrl = faviconUrl,
            description = effectiveDesc,
            contentType = contentType,
            extractionStrategy = strategy,
            categories = distinctCategories,
            items = finalItems,
            feedUrl = activeFeedUrl,
            apiBaseUrl = activeApiBase,
            nextPageUrl = nextPageUrl,
            robotsAllowed = robotsPolicy.isPathAllowed("/"),
            warningMessage = warning
        )
    }

    suspend fun fetchCategoryOrPage(
        pageUrl: String,
        categoryName: String = "",
        apiBaseUrl: String = ""
    ): Pair<List<ExtractedWebsiteItem>, String?> = withContext(Dispatchers.IO) {
        if (apiBaseUrl.isNotBlank() && pageUrl.startsWith(apiBaseUrl)) {
            val wpItems = fetchWordPressPostsUrl(pageUrl, categoryName)
            val nextPage = incrementWordPressPageUrl(pageUrl, wpItems.size >= 15)
            return@withContext wpItems to nextPage
        }

        val resp = httpClient.fetchText(pageUrl, checkRobots = true)
        val check = AccessRestrictionDetector.inspect(pageUrl, resp.finalUrl, resp.statusCode, resp.body)
        if (!check.isAllowed) {
            throw AccessRestrictedException(check.reason ?: "تعذر قراءة هذه الصفحة")
        }

        if (RssAtomParser.looksLikeFeed(resp.contentType, resp.body)) {
            val feed = RssAtomParser.parse(resp.body, resp.finalUrl)
            return@withContext feed.items to null
        }

        val doc = Jsoup.parse(resp.body, resp.finalUrl)
        val merged = linkedMapOf<String, ExtractedWebsiteItem>()
        HtmlContentExtractor.extractJsonLd(doc, resp.finalUrl).items.forEach {
            mergeItem(merged, it.copy(category = it.category.ifBlank { categoryName }))
        }
        HtmlContentExtractor.extractSemanticItems(doc, resp.finalUrl, defaultCategory = categoryName).forEach {
            mergeItem(merged, it)
        }
        val nextUrl = HtmlContentExtractor.extractPaginationNextUrl(doc, resp.finalUrl)
        merged.values.toList() to nextUrl
    }

    suspend fun fetchItemDetail(itemUrl: String): WebsiteDetailResult = withContext(Dispatchers.IO) {
        val resp = httpClient.fetchText(itemUrl, checkRobots = true)
        val check = AccessRestrictionDetector.inspect(itemUrl, resp.finalUrl, resp.statusCode, resp.body)
        if (!check.isAllowed) {
            throw AccessRestrictedException(check.reason ?: "هذا المحتوى مقيّد الوصول")
        }
        HtmlContentExtractor.extractDetailPage(resp.body, resp.finalUrl)
    }

    suspend fun searchWordPressLive(apiBaseUrl: String, query: String): List<ExtractedWebsiteItem> =
        withContext(Dispatchers.IO) {
            if (apiBaseUrl.isBlank() || query.isBlank()) return@withContext emptyList()
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "${apiBaseUrl.trimEnd('/')}/wp/v2/posts?search=$encoded&_embed&per_page=15"
            runCatching { fetchWordPressPostsUrl(url, "") }.getOrDefault(emptyList())
        }

    private data class WordPressBatch(
        val items: List<ExtractedWebsiteItem>,
        val categories: List<WebsiteCategoryLink>,
        val hasNextPage: Boolean
    )

    private suspend fun fetchWordPressApi(apiBaseUrl: String, page: Int): WordPressBatch {
        val base = apiBaseUrl.trimEnd('/')
        val categoriesMap = mutableMapOf<Int, String>()
        val categoryLinks = mutableListOf<WebsiteCategoryLink>()

        runCatching {
            val catResp = httpClient.fetchText("$base/wp/v2/categories?per_page=12&orderby=count&order=desc", checkRobots = true)
            if (catResp.statusCode in 200..299 && catResp.body.trimStart().startsWith("[")) {
                val arr = JSONArray(catResp.body)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optInt("id", -1)
                    val name = RssAtomParser.cleanPlainText(obj.optString("name"))
                    val count = obj.optInt("count", 0)
                    if (id > 0 && name.isNotBlank() && count > 0) {
                        categoriesMap[id] = name
                        categoryLinks.add(
                            WebsiteCategoryLink(
                                name = name,
                                url = "$base/wp/v2/posts?categories=$id&_embed&per_page=20&page=1"
                            )
                        )
                    }
                }
            }
        }

        val postsUrl = "$base/wp/v2/posts?_embed&per_page=20&page=$page"
        val items = fetchWordPressPostsUrl(postsUrl, "", categoriesMap)
        return WordPressBatch(
            items = items,
            categories = categoryLinks,
            hasNextPage = items.size >= 18
        )
    }

    private suspend fun fetchWordPressPostsUrl(
        postsUrl: String,
        fallbackCategory: String,
        categoriesMap: Map<Int, String> = emptyMap()
    ): List<ExtractedWebsiteItem> {
        val resp = httpClient.fetchText(postsUrl, checkRobots = true, acceptHeader = "application/json")
        if (resp.statusCode !in 200..299 || !resp.body.trimStart().startsWith("[")) {
            return emptyList()
        }
        val arr = JSONArray(resp.body)
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val link = obj.optString("link").trim()
                val safeLink = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(link) }.getOrNull()
                    ?: continue
                val title = RssAtomParser.cleanPlainText(obj.optJSONObject("title")?.optString("rendered").orEmpty())
                if (title.isBlank()) continue

                val excerptHtml = obj.optJSONObject("excerpt")?.optString("rendered").orEmpty()
                val contentHtml = obj.optJSONObject("content")?.optString("rendered").orEmpty()
                val summary = RssAtomParser.cleanPlainText(excerptHtml).take(280)
                val fullText = RssAtomParser.htmlToReadableParagraphs(contentHtml)

                val embedded = obj.optJSONObject("_embedded")
                val imageUrl = extractWpFeaturedImage(embedded, contentHtml, safeLink)
                val author = embedded?.optJSONArray("author")?.optJSONObject(0)?.optString("name")?.trim().orEmpty()
                val catId = obj.optJSONArray("categories")?.optInt(0, -1) ?: -1
                val catName = categoriesMap[catId]
                    ?: embedded?.optJSONArray("wp:term")?.optJSONArray(0)?.optJSONObject(0)?.optString("name")?.trim()
                    ?: fallbackCategory

                val dateRaw = obj.optString("date_gmt").ifBlank { obj.optString("date") }
                val pubMs = RssAtomParser.parseDateMillis(dateRaw)

                add(
                    ExtractedWebsiteItem(
                        url = safeLink,
                        title = title,
                        summary = summary.ifBlank { fullText.take(260) },
                        fullContent = fullText,
                        imageUrl = imageUrl,
                        category = catName,
                        author = author,
                        publishedAtText = RssAtomParser.formatDisplayDate(dateRaw, pubMs),
                        publishedAtMs = pubMs,
                        isDetailComplete = fullText.length >= 250
                    )
                )
            }
        }
    }

    private fun extractWpFeaturedImage(embedded: JSONObject?, contentHtml: String, baseUrl: String): String {
        val mediaArr = embedded?.optJSONArray("wp:featuredmedia")
        val mediaUrl = mediaArr?.optJSONObject(0)?.optString("source_url")?.trim().orEmpty()
        if (mediaUrl.isNotBlank()) {
            runCatching { return UrlSecurityValidator.normalizeAndValidateSyntax(mediaUrl) }
        }
        if (contentHtml.contains("<img", ignoreCase = true)) {
            val imgSrc = Jsoup.parseBodyFragment(contentHtml, baseUrl).selectFirst("img[src]")?.absUrl("src").orEmpty()
            runCatching { return UrlSecurityValidator.normalizeAndValidateSyntax(imgSrc) }
        }
        return ""
    }

    private fun incrementWordPressPageUrl(url: String, hasMore: Boolean): String? {
        if (!hasMore) return null
        val match = Regex("""([?&]page=)(\d+)""").find(url)
        return if (match != null) {
            val nextNum = (match.groupValues[2].toIntOrNull() ?: 1) + 1
            url.replaceRange(match.range, "${match.groupValues[1]}$nextNum")
        } else {
            val sep = if (url.contains("?")) "&" else "?"
            "${url}${sep}page=2"
        }
    }

    private fun mergeItem(map: LinkedHashMap<String, ExtractedWebsiteItem>, candidate: ExtractedWebsiteItem) {
        val key = candidate.url.trimEnd('/')
        val existing = map[key]
        if (existing == null) {
            map[key] = candidate
        } else {
            // Keep the richer fields across strategies (e.g. JSON-LD price/rating + RSS full text + HTML image)
            map[key] = existing.copy(
                summary = if (existing.summary.length >= candidate.summary.length) existing.summary else candidate.summary,
                fullContent = if (existing.fullContent.length >= candidate.fullContent.length) existing.fullContent else candidate.fullContent,
                imageUrl = existing.imageUrl.ifBlank { candidate.imageUrl },
                category = existing.category.ifBlank { candidate.category },
                author = existing.author.ifBlank { candidate.author },
                publishedAtText = existing.publishedAtText.ifBlank { candidate.publishedAtText },
                publishedAtMs = if (existing.publishedAtMs > 0L) existing.publishedAtMs else candidate.publishedAtMs,
                priceText = existing.priceText.ifBlank { candidate.priceText },
                ratingText = existing.ratingText.ifBlank { candidate.ratingText },
                durationText = existing.durationText.ifBlank { candidate.durationText },
                mediaUrl = existing.mediaUrl.ifBlank { candidate.mediaUrl },
                mediaType = existing.mediaType.ifBlank { candidate.mediaType },
                isDetailComplete = existing.isDetailComplete || candidate.isDetailComplete
            )
        }
    }
}
