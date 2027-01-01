package com.sonaflow.player.webengine

import org.json.JSONArray
import org.json.JSONObject

enum class WebsiteContentType(
    val code: String,
    val arabicLabel: String,
    val sectionTitle: String,
    val badgeIcon: String
) {
    NEWS("NEWS", "أخبار", "قسم الأخبار", "📰"),
    BLOG("BLOG", "مدونة ومقالات", "قسم المقالات", "✍️"),
    MEDIA_VIDEO("MEDIA_VIDEO", "وسائط وفيديو", "قسم الوسائط والفيديو", "🎬"),
    SHOPPING("SHOPPING", "متجر ومنتجات", "قسم المنتجات", "🛍️"),
    EDUCATION("EDUCATION", "تعليمي ومعرفي", "قسم التعليم", "🎓"),
    DOCUMENTATION("DOCUMENTATION", "التوثيق والمراجع", "قسم التوثيق", "📚"),
    GENERAL("GENERAL", "محتوى متنوع", "قسم المحتوى", "🌐");

    val prefersGridLayout: Boolean
        get() = this == MEDIA_VIDEO || this == SHOPPING

    companion object {
        fun fromCode(code: String?): WebsiteContentType =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: GENERAL
    }
}

enum class WebsiteConnectionStatus(
    val code: String,
    val arabicLabel: String
) {
    CONNECTED("CONNECTED", "متصل"),
    SYNCING("SYNCING", "جاري التحليل والمزامنة..."),
    RESTRICTED("RESTRICTED", "مقيّد الوصول / محمي"),
    ERROR("ERROR", "تعذر الاتصال"),
    DISCONNECTED("DISCONNECTED", "غير متصل");

    companion object {
        fun fromCode(code: String?): WebsiteConnectionStatus =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: DISCONNECTED
    }
}

enum class WebsiteSyncStatus(
    val code: String,
    val arabicLabel: String
) {
    IDLE("IDLE", "جاهز"),
    SYNCING("SYNCING", "جاري التحديث..."),
    SUCCESS("SUCCESS", "محدّث"),
    PARTIAL("PARTIAL", "تحديث جزئي"),
    NO_CONTENT("NO_CONTENT", "بدون محتوى مستخرج"),
    FAILED("FAILED", "فشلت المزامنة");

    companion object {
        fun fromCode(code: String?): WebsiteSyncStatus =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: IDLE
    }
}

enum class ExtractionStrategy(
    val code: String,
    val arabicLabel: String
) {
    WORDPRESS_API("WORDPRESS_API", "WordPress REST API"),
    RSS_ATOM("RSS_ATOM", "RSS / Atom Feed"),
    XML_SITEMAP("XML_SITEMAP", "XML Sitemap"),
    JSON_LD("JSON_LD", "Schema.org JSON-LD"),
    SEMANTIC_HTML("SEMANTIC_HTML", "Semantic HTML"),
    JS_RENDERED("JS_RENDERED", "معالجة JavaScript"),
    EMBEDDED_BROWSER("EMBEDDED_BROWSER", "التصفح المدمج"),
    HYBRID("HYBRID", "تحليل هجين متعدد المصادر");

    companion object {
        fun fromCode(code: String?): ExtractionStrategy =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SEMANTIC_HTML
    }
}

data class WebsiteCategoryLink(
    val name: String,
    val url: String
)

data class WebsiteRelatedLink(
    val title: String,
    val url: String
)

data class ExtractedWebsiteItem(
    val url: String,
    val title: String,
    val summary: String = "",
    val fullContent: String = "",
    val imageUrl: String = "",
    val category: String = "",
    val author: String = "",
    val publishedAtText: String = "",
    val publishedAtMs: Long = 0L,
    val priceText: String = "",
    val ratingText: String = "",
    val durationText: String = "",
    val mediaUrl: String = "",
    val mediaType: String = "", // "VIDEO", "AUDIO", "YOUTUBE", ""
    val relatedLinks: List<WebsiteRelatedLink> = emptyList(),
    val isDetailComplete: Boolean = false
)

data class WebsiteAnalysisResult(
    val name: String,
    val inputUrl: String,
    val canonicalBaseUrl: String,
    val faviconUrl: String,
    val description: String,
    val contentType: WebsiteContentType,
    val extractionStrategy: ExtractionStrategy,
    val categories: List<WebsiteCategoryLink>,
    val items: List<ExtractedWebsiteItem>,
    val feedUrl: String? = null,
    val apiBaseUrl: String? = null,
    val nextPageUrl: String? = null,
    val robotsAllowed: Boolean = true,
    val embeddingAllowed: Boolean = false,
    val embeddedModeRecommended: Boolean = false,
    val extractionStatusMessage: String = "",
    val availableFeatures: List<String> = emptyList(),
    val warningMessage: String? = null
)

data class WebsiteDetailResult(
    val url: String,
    val title: String,
    val bodyParagraphs: List<String>,
    val heroImageUrl: String,
    val galleryImages: List<String>,
    val author: String,
    val publishedAtText: String,
    val category: String,
    val priceText: String,
    val ratingText: String,
    val durationText: String,
    val mediaUrl: String,
    val mediaType: String,
    val relatedLinks: List<WebsiteRelatedLink>
)

object WebsiteJsonCodec {
    fun encodeStringList(values: List<String>): String {
        val arr = JSONArray()
        values.forEach { if (it.isNotBlank()) arr.put(it) }
        return arr.toString()
    }

    fun decodeStringList(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeCategories(categories: List<WebsiteCategoryLink>): String {
        val arr = JSONArray()
        categories.forEach { cat ->
            arr.put(
                JSONObject().apply {
                    put("name", cat.name)
                    put("url", cat.url)
                }
            )
        }
        return arr.toString()
    }

    fun decodeCategories(json: String?): List<WebsiteCategoryLink> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    val url = obj.optString("url").trim()
                    if (name.isNotBlank() && url.isNotBlank()) {
                        add(WebsiteCategoryLink(name, url))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeRelatedLinks(links: List<WebsiteRelatedLink>): String {
        val arr = JSONArray()
        links.forEach { link ->
            arr.put(
                JSONObject().apply {
                    put("title", link.title)
                    put("url", link.url)
                }
            )
        }
        return arr.toString()
    }

    fun decodeRelatedLinks(json: String?): List<WebsiteRelatedLink> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = obj.optString("title").trim()
                    val url = obj.optString("url").trim()
                    if (title.isNotBlank() && url.isNotBlank()) {
                        add(WebsiteRelatedLink(title, url))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
