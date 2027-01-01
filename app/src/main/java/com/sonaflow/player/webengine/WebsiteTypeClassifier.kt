package com.sonaflow.player.webengine

import java.util.Locale

/**
 * Multi-signal automatic website classifier that determines the optimal section type & UI layout
 * without any hardcoded per-domain template list.
 */
object WebsiteTypeClassifier {

    fun classify(
        url: String,
        siteName: String,
        description: String,
        ogType: String,
        schemaTypes: Set<String>,
        categories: List<WebsiteCategoryLink>,
        items: List<ExtractedWebsiteItem>
    ): WebsiteContentType {
        val scores = mutableMapOf(
            WebsiteContentType.NEWS to 0,
            WebsiteContentType.BLOG to 0,
            WebsiteContentType.MEDIA_VIDEO to 0,
            WebsiteContentType.SHOPPING to 0,
            WebsiteContentType.EDUCATION to 0,
            WebsiteContentType.DOCUMENTATION to 0
        )

        // 1. Strongest signal: Schema.org JSON-LD @type declarations
        for (rawType in schemaTypes) {
            val t = rawType.lowercase(Locale.US)
            when {
                t.contains("newsarticle") || t.contains("newsmedia") || t.contains("reportage") ->
                    scores[WebsiteContentType.NEWS] = scores.getValue(WebsiteContentType.NEWS) + 10
                t == "product" || t == "offer" || t == "store" || t == "onlinestore" ->
                    scores[WebsiteContentType.SHOPPING] = scores.getValue(WebsiteContentType.SHOPPING) + 12
                t == "movie" || t == "tvseries" || t == "tvepisode" || t == "videoobject" || t == "broadcastevent" ->
                    scores[WebsiteContentType.MEDIA_VIDEO] = scores.getValue(WebsiteContentType.MEDIA_VIDEO) + 11
                t == "techarticle" || t == "apireference" || t == "softwaresourcecode" ->
                    scores[WebsiteContentType.DOCUMENTATION] = scores.getValue(WebsiteContentType.DOCUMENTATION) + 11
                t == "course" || t == "learningresource" || t == "educationalorganization" || t == "scholarlyarticle" ->
                    scores[WebsiteContentType.EDUCATION] = scores.getValue(WebsiteContentType.EDUCATION) + 10
                t == "blogposting" || t == "blog" || t == "article" ->
                    scores[WebsiteContentType.BLOG] = scores.getValue(WebsiteContentType.BLOG) + 6
            }
        }

        // 2. OpenGraph og:type signal
        val og = ogType.lowercase(Locale.US)
        when {
            og.contains("product") -> scores[WebsiteContentType.SHOPPING] = scores.getValue(WebsiteContentType.SHOPPING) + 8
            og.contains("video") || og.contains("movie") ->
                scores[WebsiteContentType.MEDIA_VIDEO] = scores.getValue(WebsiteContentType.MEDIA_VIDEO) + 8
            og.contains("article") -> scores[WebsiteContentType.BLOG] = scores.getValue(WebsiteContentType.BLOG) + 3
        }

        // 3. Extracted item feature signals
        if (items.isNotEmpty()) {
            val pricedCount = items.count { it.priceText.isNotBlank() }
            val videoCount = items.count { it.mediaType == "VIDEO" || it.mediaType == "YOUTUBE" || it.durationText.isNotBlank() }
            val datedCount = items.count { it.publishedAtMs > 0L || it.publishedAtText.isNotBlank() }
            val ratedCount = items.count { it.ratingText.isNotBlank() }

            if (pricedCount >= 2 || pricedCount.toFloat() / items.size >= 0.25f) {
                scores[WebsiteContentType.SHOPPING] = scores.getValue(WebsiteContentType.SHOPPING) + 12
            }
            if (videoCount >= 2 || videoCount.toFloat() / items.size >= 0.25f) {
                scores[WebsiteContentType.MEDIA_VIDEO] = scores.getValue(WebsiteContentType.MEDIA_VIDEO) + 10
            }
            if (ratedCount >= 2 && pricedCount == 0) {
                scores[WebsiteContentType.MEDIA_VIDEO] = scores.getValue(WebsiteContentType.MEDIA_VIDEO) + 4
            }
            if (datedCount.toFloat() / items.size >= 0.45f) {
                scores[WebsiteContentType.NEWS] = scores.getValue(WebsiteContentType.NEWS) + 3
                scores[WebsiteContentType.BLOG] = scores.getValue(WebsiteContentType.BLOG) + 3
            }
        }

        // 4. Multilingual vocabulary signals across URL, site name, description, and discovered navigation
        val corpus = buildString {
            append(url).append(' ')
            append(siteName).append(' ')
            append(description).append(' ')
            categories.forEach { append(it.name).append(' ') }
            items.take(8).forEach { append(it.title).append(' ').append(it.category).append(' ') }
        }.lowercase(Locale.US)

        val newsTerms = listOf("news", "breaking", "politics", "world", "economy", "headline", "journal", "bbc", "reuters", "أخبار", "عاجل", "سياسة", "اقتصاد", "صحيفة", "الجزيرة")
        val shopTerms = listOf("shop", "store", "cart", "buy", "price", "checkout", "deals", "catalog", "products", "متجر", "تسوق", "منتجات", "سلة", "شراء", "عروض")
        val mediaTerms = listOf("movie", "movies", "cinema", "film", "series", "episode", "season", "watch", "trailer", "video", "archive.org", "أفلام", "مسلسلات", "حلقات", "سينما", "فيديو", "مشاهدة")
        val eduTerms = listOf("wiki", "wikipedia", "encyclopedia", "tutorial", "course", "learn", "academy", "university", "lesson", "تعليم", "دورات", "دروس", "موسوعة", "أكاديمية", "شرح")
        val docsTerms = listOf("docs", "documentation", "reference", "api", "sdk", "manual", "developer", "mdn", "readthedocs", "guide", "specification", "توثيق", "مرجع", "دليل المطور")
        val blogTerms = listOf("blog", "essay", "medium", "substack", "dev.to", "wordpress", "posts", "opinion", "مدونة", "مقالات", "مقال")

        scores[WebsiteContentType.NEWS] = scores.getValue(WebsiteContentType.NEWS) + countMatches(corpus, newsTerms) * 3
        scores[WebsiteContentType.SHOPPING] = scores.getValue(WebsiteContentType.SHOPPING) + countMatches(corpus, shopTerms) * 3
        scores[WebsiteContentType.MEDIA_VIDEO] = scores.getValue(WebsiteContentType.MEDIA_VIDEO) + countMatches(corpus, mediaTerms) * 3
        scores[WebsiteContentType.EDUCATION] = scores.getValue(WebsiteContentType.EDUCATION) + countMatches(corpus, eduTerms) * 4
        scores[WebsiteContentType.DOCUMENTATION] = scores.getValue(WebsiteContentType.DOCUMENTATION) + countMatches(corpus, docsTerms) * 4
        scores[WebsiteContentType.BLOG] = scores.getValue(WebsiteContentType.BLOG) + countMatches(corpus, blogTerms) * 3

        val lowerUrl = url.lowercase(Locale.US)
        if (lowerUrl.contains(".edu") || lowerUrl.contains("wikipedia.org")) {
            scores[WebsiteContentType.EDUCATION] = scores.getValue(WebsiteContentType.EDUCATION) + 6
        }
        if (lowerUrl.contains("docs.") || lowerUrl.contains("/docs") || lowerUrl.contains("developer.") || lowerUrl.contains("readthedocs")) {
            scores[WebsiteContentType.DOCUMENTATION] = scores.getValue(WebsiteContentType.DOCUMENTATION) + 8
        }

        val winner = scores.maxByOrNull { it.value }
        return if (winner != null && winner.value >= 3) {
            winner.key
        } else {
            WebsiteContentType.GENERAL
        }
    }

    private fun countMatches(corpus: String, terms: List<String>): Int {
        var hits = 0
        for (term in terms) {
            if (corpus.contains(term)) hits++
        }
        return hits.coerceAtMost(5)
    }
}
