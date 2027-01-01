package com.sonaflow.player

import com.sonaflow.player.webengine.AccessCheckResult
import com.sonaflow.player.webengine.AccessRestrictedException
import com.sonaflow.player.webengine.AccessRestrictionDetector
import com.sonaflow.player.webengine.DynamicWebsiteAnalyzer
import com.sonaflow.player.webengine.EmbeddingPolicyChecker
import com.sonaflow.player.webengine.ExtractedWebsiteItem
import com.sonaflow.player.webengine.ExtractionStrategy
import com.sonaflow.player.webengine.HtmlContentExtractor
import com.sonaflow.player.webengine.JsDomRenderer
import com.sonaflow.player.webengine.RobotsPolicy
import com.sonaflow.player.webengine.RssAtomParser
import com.sonaflow.player.webengine.SafeHttpResponse
import com.sonaflow.player.webengine.SitemapParser
import com.sonaflow.player.webengine.UnsafeUrlException
import com.sonaflow.player.webengine.UrlSecurityValidator
import com.sonaflow.player.webengine.WebsiteContentType
import com.sonaflow.player.webengine.WebsiteIntegrationRepository
import com.sonaflow.player.webengine.WebsiteSyncDiffEngine
import com.sonaflow.player.webengine.WebsiteSyncStatus
import com.sonaflow.player.webengine.WebsiteTypeClassifier
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress

class WebsiteIntegrationEngineTest {

    // ==================== 1. SSRF & URL SECURITY TESTS ====================

    @Test
    fun urlSecurityValidator_acceptsPublicUrlsAndNormalizesBareDomains() {
        assertEquals("https://example.com", UrlSecurityValidator.normalizeAndValidateSyntax("example.com"))
        assertEquals("https://news.ycombinator.com/news", UrlSecurityValidator.normalizeAndValidateSyntax("https://news.ycombinator.com/news"))
        assertEquals("https://en.wikipedia.org", UrlSecurityValidator.extractCanonicalBaseUrl("https://en.wikipedia.org/wiki/Android"))
        assertTrue(UrlSecurityValidator.isSafePublicAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(UrlSecurityValidator.isSafePublicAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun urlSecurityValidator_blocksSsrfPrivateIpsLocalhostMetadataAndUnsafeSchemes() {
        val forbiddenUrls = listOf(
            "http://localhost/admin",
            "http://127.0.0.1:8080/secret",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/internal",
            "http://172.16.10.5/",
            "http://192.168.1.1/router",
            "http://100.64.0.5/",
            "http://[::1]/",
            "http://[fc00::1]/",
            "http://[fe80::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://metadata.google.internal/computeMetadata/v1/",
            "http://printer.local/",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "ftp://example.com/file",
            "https://user:pass@example.com/",
            "https://example.com:6379/"
        )

        for (bad in forbiddenUrls) {
            try {
                UrlSecurityValidator.normalizeAndValidateSyntax(bad)
                fail("Expected UnsafeUrlException for: $bad")
            } catch (_: UnsafeUrlException) {
                // Expected security rejection
            }
        }

        // Direct IP check for IPv4-mapped IPv6 cloud metadata
        assertFalse(UrlSecurityValidator.isSafePublicAddress(InetAddress.getByName("::ffff:169.254.169.254")))
        assertFalse(UrlSecurityValidator.isSafePublicAddress(InetAddress.getByName("192.168.0.1")))
    }

    // ==================== 2. ROBOTS.TXT COMPLIANCE TESTS ====================

    @Test
    fun robotsPolicy_enforcesDisallowAllowPrecedenceWildcardsAndSitemaps() {
        val robots = """
            User-agent: *
            Disallow: /private/
            Allow: /private/public-post
            Disallow: /*.pdf$
            Crawl-delay: 2
            Sitemap: https://example.com/sitemap.xml
        """.trimIndent()

        val policy = RobotsPolicy.parse(robots)
        assertTrue(policy.isPathAllowed("/"))
        assertTrue(policy.isPathAllowed("/articles/hello"))
        assertFalse(policy.isPathAllowed("/private/secret"))
        assertTrue(policy.isPathAllowed("/private/public-post"))
        assertFalse(policy.isPathAllowed("/docs/manual.pdf"))
        assertTrue(policy.isPathAllowed("/docs/manual.html"))
        assertEquals(2000L, policy.crawlDelayMs)
        assertEquals(listOf("https://example.com/sitemap.xml"), policy.sitemaps)

        val specificRobots = """
            User-agent: *
            Allow: /

            User-agent: SonaFlowReader
            Disallow: /restricted/
        """.trimIndent()
        val specificPolicy = RobotsPolicy.parse(specificRobots, "SonaFlowReader")
        assertFalse(specificPolicy.isPathAllowed("/restricted/data"))
        assertTrue(specificPolicy.isPathAllowed("/open/data"))
    }

    // ==================== 3. ACCESS RESTRICTION & CAPTCHA DETECTOR ====================

    @Test
    fun accessRestrictionDetector_haltsOnCaptchaCloudflarePaywallAuthAndHttpErrors() {
        assertTrue(
            AccessRestrictionDetector.inspect("https://a.com", "https://a.com", 403, "Forbidden").isRestricted
        )
        assertTrue(
            AccessRestrictionDetector.inspect(
                "https://a.com",
                "https://a.com",
                200,
                "<html><title>Just a moment...</title><div class='cf-turnstile'></div></html>"
            ).isRestricted
        )
        assertTrue(
            AccessRestrictionDetector.inspect(
                "https://a.com/article",
                "https://a.com/article",
                200,
                """<script type="application/ld+json">{"@type":"NewsArticle","isAccessibleForFree":false}</script>"""
            ).isRestricted
        )
        assertTrue(
            AccessRestrictionDetector.inspect(
                "https://a.com/members",
                "https://a.com/login",
                200,
                "<form><input type=\"password\" name=\"pw\"></form>"
            ).isRestricted
        )
        assertTrue(
            AccessRestrictionDetector.inspect(
                "https://a.com/blog",
                "https://a.com/blog",
                200,
                "<html><body><article><h1>Public Post</h1><p>Welcome everyone to this open article.</p></article></body></html>"
            ).isAllowed
        )
    }

    // ==================== 4. RSS 2.0 & ATOM 1.0 PARSING ====================

    @Test
    fun rssAtomParser_parsesRssAndAtomWithThumbnailsAndOpenMediaEnclosures() {
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <channel>
                <title>Tech &amp; Science Daily</title>
                <description>Latest open journalism</description>
                <link>https://news.example.com</link>
                <item>
                  <title>Open Space Telescope Captures New Nebula</title>
                  <link>https://news.example.com/space/nebula</link>
                  <description><![CDATA[<p>Scientists published stunning open-access imagery today.</p>]]></description>
                  <category>Science</category>
                  <dc:creator>Dr. Layla</dc:creator>
                  <pubDate>Thu, 31 Dec 2026 12:00:00 +0000</pubDate>
                  <media:thumbnail url="https://cdn.example.com/nebula.jpg"/>
                  <enclosure url="https://cdn.example.com/nebula.mp4" type="video/mp4"/>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        assertTrue(RssAtomParser.looksLikeFeed("application/rss+xml", rssXml))
        val rss = RssAtomParser.parse(rssXml, "https://news.example.com/rss.xml")
        assertEquals("Tech & Science Daily", rss.feedTitle)
        assertEquals(1, rss.items.size)
        val item = rss.items.first()
        assertEquals("Open Space Telescope Captures New Nebula", item.title)
        assertEquals("https://cdn.example.com/nebula.jpg", item.imageUrl)
        assertEquals("https://cdn.example.com/nebula.mp4", item.mediaUrl)
        assertEquals("VIDEO", item.mediaType)
        assertEquals("Science", item.category)
        assertEquals("Dr. Layla", item.author)
        assertTrue(item.publishedAtMs > 0L)

        val atomXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Kotlin Engineering Blog</title>
              <subtitle>Deep dives on Android</subtitle>
              <link href="https://blog.example.com/"/>
              <entry>
                <title>Building Fast RecyclerViews</title>
                <link rel="alternate" href="https://blog.example.com/posts/rv"/>
                <author><name>Omar</name></author>
                <published>2026-12-30T10:00:00Z</published>
                <category term="Android"/>
                <summary>Practical tips for 60fps DiffUtil lists on Android devices.</summary>
              </entry>
            </feed>
        """.trimIndent()

        assertTrue(RssAtomParser.looksLikeFeed("application/atom+xml", atomXml))
        val atom = RssAtomParser.parse(atomXml, "https://blog.example.com/atom.xml")
        assertEquals("Kotlin Engineering Blog", atom.feedTitle)
        assertEquals(1, atom.items.size)
        assertEquals("Building Fast RecyclerViews", atom.items.first().title)
        assertEquals("Android", atom.items.first().category)
    }

    // ==================== 5. DYNAMIC EXTRACTION & AUTO CLASSIFICATION ====================

    @Test
    fun dynamicExtractorAndClassifier_detectsNewsShoppingMediaEducationAndDetailPages() {
        // A. Shopping Website (Schema.org Product + Prices -> Grid Layout)
        val shopHtml = """
            <html lang="en">
            <head>
              <title>Citrus Gear Store</title>
              <meta property="og:site_name" content="Citrus Gear Store"/>
              <script type="application/ld+json">
              {
                "@context":"https://schema.org",
                "@type":"ItemList",
                "itemListElement":[
                  {
                    "@type":"Product",
                    "name":"Studio Wireless Headphones",
                    "url":"https://shop.example.com/p/headphones",
                    "image":"https://shop.example.com/img/hp.jpg",
                    "description":"Active noise cancelling over-ear headphones.",
                    "offers":{"@type":"Offer","price":"149.99","priceCurrency":"USD"},
                    "aggregateRating":{"@type":"AggregateRating","ratingValue":"4.8","bestRating":"5"}
                  },
                  {
                    "@type":"Product",
                    "name":"Mechanical Compact Keyboard",
                    "url":"https://shop.example.com/p/keyboard",
                    "image":"https://shop.example.com/img/kb.jpg",
                    "offers":{"@type":"Offer","price":"89.00","priceCurrency":"USD"}
                  }
                ]
              }
              </script>
            </head>
            <body>
              <header><nav>
                <a href="/electronics">Electronics</a>
                <a href="/audio">Audio</a>
                <a href="/login">Login</a>
              </nav></header>
              <a rel="next" href="https://shop.example.com/page/2">Next</a>
            </body></html>
        """.trimIndent()

        val shopDoc = Jsoup.parse(shopHtml, "https://shop.example.com")
        val shopLd = HtmlContentExtractor.extractJsonLd(shopDoc, "https://shop.example.com")
        val shopCats = HtmlContentExtractor.extractNavigationCategories(shopDoc, "https://shop.example.com")
        val shopType = WebsiteTypeClassifier.classify(
            url = "https://shop.example.com",
            siteName = "Citrus Gear Store",
            description = "Online catalog",
            ogType = "website",
            schemaTypes = shopLd.schemaTypes,
            categories = shopCats,
            items = shopLd.items
        )
        assertEquals(WebsiteContentType.SHOPPING, shopType)
        assertTrue(shopType.prefersGridLayout)
        assertEquals(2, shopLd.items.size)
        assertEquals("149.99 USD", shopLd.items.first().priceText)
        assertEquals("★ 4.8/5", shopLd.items.first().ratingText)
        // Login link must be excluded from discovered categories
        assertTrue(shopCats.any { it.name == "Electronics" })
        assertFalse(shopCats.any { it.name.equals("Login", true) })
        assertEquals("https://shop.example.com/page/2", HtmlContentExtractor.extractPaginationNextUrl(shopDoc, "https://shop.example.com"))

        // B. Educational Website
        val eduType = WebsiteTypeClassifier.classify(
            url = "https://academy.example.edu/courses",
            siteName = "Open CS Academy",
            description = "Free tutorials and courses",
            ogType = "website",
            schemaTypes = setOf("Course", "LearningResource"),
            categories = emptyList(),
            items = emptyList()
        )
        assertEquals(WebsiteContentType.EDUCATION, eduType)

        // C. Open Video / Cinema Website + WordPress API Discovery + Detail Page Extraction
        val mediaDetailHtml = """
            <html>
            <head>
              <title>Classic Public Domain Film (1955)</title>
              <link rel="https://api.w.org/" href="https://archive.example.org/wp-json/"/>
              <meta property="og:image" content="https://archive.example.org/posters/film.jpg"/>
            </head>
            <body>
              <main>
                <article>
                  <h1>Classic Public Domain Film</h1>
                  <video controls><source src="https://archive.example.org/media/film.mp4" type="video/mp4"/></video>
                  <p>This restored public-domain feature film is freely licensed for streaming and study across devices.</p>
                  <p>Directed in 1955, it showcases pioneering cinematography and crisp audio restoration.</p>
                  <a href="https://archive.example.org/films/related-classic">Watch Another Public Domain Documentary</a>
                </article>
              </main>
            </body></html>
        """.trimIndent()

        val mediaDoc = Jsoup.parse(mediaDetailHtml, "https://archive.example.org/films/classic")
        assertEquals("https://archive.example.org/wp-json", HtmlContentExtractor.discoverWordPressApiBase(mediaDoc, "https://archive.example.org"))

        val detail = HtmlContentExtractor.extractDetailPage(mediaDetailHtml, "https://archive.example.org/films/classic")
        assertEquals("Classic Public Domain Film", detail.title)
        assertEquals("https://archive.example.org/media/film.mp4", detail.mediaUrl)
        assertEquals("VIDEO", detail.mediaType)
        assertEquals(2, detail.bodyParagraphs.size)
        assertTrue(detail.relatedLinks.any { it.url == "https://archive.example.org/films/related-classic" })
    }

    // ==================== 6. SYNC DIFFING & DEDUPLICATION ====================

    @Test
    fun websiteSyncDiffEngine_deduplicatesAndTracksAddedUpdatedRemovedItems() {
        val siteId = WebsiteSyncDiffEngine.computeWebsiteId("https://news.example.com")
        val initial = listOf(
            ExtractedWebsiteItem("https://news.example.com/a", "Article A", summary = "First draft"),
            ExtractedWebsiteItem("https://news.example.com/a", "Article A Duplicate", summary = "Dup"),
            ExtractedWebsiteItem("https://news.example.com/b", "Article B", summary = "Unchanged"),
            ExtractedWebsiteItem("https://news.example.com/c", "Article C", summary = "Will be removed")
        )

        val firstDiff = WebsiteSyncDiffEngine.diff(siteId, emptyList(), initial, pruneRemoved = true, nowMs = 1000L)
        assertEquals(3, firstDiff.addedCount)
        assertEquals(0, firstDiff.updatedCount)
        assertEquals(3, firstDiff.itemsToUpsert.size)

        // Simulate cached detail already fetched for Article A
        val storedAfterFirst = firstDiff.itemsToUpsert.map {
            if (it.url.endsWith("/a")) it.copy(fullContent = "Full cached article body A", isDetailFetched = true) else it
        }

        val secondIncoming = listOf(
            ExtractedWebsiteItem("https://news.example.com/a", "Article A (Updated)", summary = "Updated summary"),
            ExtractedWebsiteItem("https://news.example.com/b", "Article B", summary = "Unchanged"),
            ExtractedWebsiteItem("https://news.example.com/d", "Article D (New)", summary = "Brand new")
        )

        val secondDiff = WebsiteSyncDiffEngine.diff(siteId, storedAfterFirst, secondIncoming, pruneRemoved = true, nowMs = 2000L)
        assertEquals(1, secondDiff.addedCount)
        assertEquals(1, secondDiff.updatedCount)
        assertEquals(1, secondDiff.removedCount)

        // Verify cached fullContent on Article A was preserved during update!
        val updatedA = secondDiff.itemsToUpsert.firstOrNull { it.url.endsWith("/a") }
        assertNotNull(updatedA)
        assertEquals("Full cached article body A", updatedA?.fullContent)
        assertTrue(updatedA?.isDetailFetched == true)
    }

    // ==================== 7. XML SITEMAP PARSING ====================

    @Test
    fun sitemapParser_parsesUrlSetAndSitemapIndexAndSkipsUtilityPaths() {
        val sitemapIndexXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
              <sitemap>
                <loc>https://docs.example.org/sitemap-older.xml</loc>
                <lastmod>2026-01-01T00:00:00Z</lastmod>
              </sitemap>
              <sitemap>
                <loc>https://docs.example.org/sitemap-latest.xml</loc>
                <lastmod>2026-12-30T10:00:00Z</lastmod>
              </sitemap>
              <sitemap>
                <loc>http://127.0.0.1/evil.xml</loc>
              </sitemap>
            </sitemapindex>
        """.trimIndent()

        assertTrue(SitemapParser.looksLikeSitemap("application/xml", sitemapIndexXml))
        val children = SitemapParser.parseSitemapIndex(sitemapIndexXml, "https://docs.example.org")
        assertEquals(2, children.size)
        assertEquals("https://docs.example.org/sitemap-latest.xml", children.first())

        val urlSetXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"
                    xmlns:image="http://www.google.com/schemas/sitemap-image/1.1"
                    xmlns:news="http://www.google.com/schemas/sitemap-news/0.9">
              <url>
                <loc>https://docs.example.org/guides/getting-started-with-kotlin.html</loc>
                <lastmod>2026-12-31T08:00:00Z</lastmod>
                <image:image><image:loc>https://docs.example.org/img/kotlin.png</image:loc></image:image>
              </url>
              <url>
                <loc>https://docs.example.org/api/coroutines-guide</loc>
                <news:news><news:title>Coroutines Reference Guide</news:title></news:news>
                <lastmod>2026-12-29T08:00:00Z</lastmod>
              </url>
              <url>
                <loc>https://docs.example.org/login</loc>
              </url>
              <url>
                <loc>https://docs.example.org/assets/banner.png</loc>
              </url>
            </urlset>
        """.trimIndent()

        val entries = SitemapParser.parseUrlSet(urlSetXml, "https://docs.example.org")
        assertEquals(2, entries.size)
        assertEquals("Getting started with kotlin", entries[0].title)
        assertEquals("Guides", entries[0].category)
        assertEquals("https://docs.example.org/img/kotlin.png", entries[0].imageUrl)
        assertEquals("Coroutines Reference Guide", entries[1].title)
        assertEquals("Api", entries[1].category)
    }

    // ==================== 8. EMBEDDING POLICY & DOCUMENTATION CLASSIFICATION ====================

    @Test
    fun embeddingPolicyChecker_respectsXFrameOptionsCspAndRestrictions() {
        val okCheck = AccessCheckResult(isAllowed = true)
        val openResp = SafeHttpResponse(
            finalUrl = "https://open.example.org",
            statusCode = 200,
            contentType = "text/html",
            body = "<html><body>Hello</body></html>",
            headers = emptyMap()
        )
        assertTrue(EmbeddingPolicyChecker.evaluate(openResp, okCheck).allowed)

        val denyXfo = openResp.copy(headers = mapOf("x-frame-options" to "DENY"))
        assertFalse(EmbeddingPolicyChecker.evaluate(denyXfo, okCheck).allowed)

        val sameOriginXfo = openResp.copy(headers = mapOf("x-frame-options" to "SAMEORIGIN"))
        assertFalse(EmbeddingPolicyChecker.evaluate(sameOriginXfo, okCheck).allowed)

        val restrictiveCsp = openResp.copy(
            headers = mapOf("content-security-policy" to "default-src 'self'; frame-ancestors 'none'")
        )
        assertFalse(EmbeddingPolicyChecker.evaluate(restrictiveCsp, okCheck).allowed)

        val openCsp = openResp.copy(
            headers = mapOf("content-security-policy" to "default-src 'self'; frame-ancestors *")
        )
        assertTrue(EmbeddingPolicyChecker.evaluate(openCsp, okCheck).allowed)

        val restrictedCheck = AccessCheckResult(isAllowed = false, isRestricted = true, reason = "CAPTCHA")
        assertFalse(EmbeddingPolicyChecker.evaluate(openResp, restrictedCheck).allowed)
    }

    @Test
    fun websiteTypeClassifier_classifiesDeveloperAndReferenceDocumentationSites() {
        val docsType = WebsiteTypeClassifier.classify(
            url = "https://docs.python.org/3/",
            siteName = "Python 3 Documentation",
            description = "Official Python library reference, tutorial, and API documentation",
            ogType = "website",
            schemaTypes = setOf("TechArticle"),
            categories = emptyList(),
            items = emptyList()
        )
        assertEquals(WebsiteContentType.DOCUMENTATION, docsType)
        assertFalse(docsType.prefersGridLayout)
    }

    // ==================== 9. MULTI-METHOD FALLBACK: PERMITTED JS SPA & EMBEDDED MODE ====================

    @Test
    fun dynamicWebsiteAnalyzer_rendersPermittedPublicSpaAndAbortsOnPostRenderCaptcha() = runBlocking {
        val spaShellHtml = """
            <html>
            <head><title>Open Public SPA</title></head>
            <body>
              <div id="root"></div>
              <script src="/a.js"></script><script src="/b.js"></script>
              <script src="/c.js"></script><script src="/d.js"></script>
            </body>
            </html>
        """.trimIndent()

        val hydratedHtml = """
            <html>
            <head><title>Open Public SPA</title></head>
            <body>
              <main>
                <article>
                  <h2><a href="https://spa.example.org/docs/quickstart">Quickstart SDK Guide</a></h2>
                  <p>Learn how to configure and run the open-source library in minutes.</p>
                </article>
                <article>
                  <h2><a href="https://spa.example.org/docs/api-reference">API Reference Overview</a></h2>
                  <p>Complete method reference for core modules and structured builders.</p>
                </article>
              </main>
            </body>
            </html>
        """.trimIndent()

        val fakeRenderer = object : JsDomRenderer {
            override suspend fun renderHtml(url: String): String = hydratedHtml
        }
        val analyzer = DynamicWebsiteAnalyzer(jsRenderer = fakeRenderer)
        val resp = SafeHttpResponse(
            finalUrl = "https://spa.example.org/",
            statusCode = 200,
            contentType = "text/html",
            body = spaShellHtml,
            headers = emptyMap()
        )

        val result = analyzer.analyzeFetchedResponse(
            validatedUrl = "https://spa.example.org/",
            response = resp,
            robotsPolicy = RobotsPolicy.ALLOW_ALL,
            allowNetworkEnrichment = false
        )
        assertEquals(ExtractionStrategy.JS_RENDERED, result.extractionStrategy)
        assertEquals(2, result.items.size)
        assertTrue(result.embeddingAllowed)
        assertFalse(result.embeddedModeRecommended)

        // Now verify post-render CAPTCHA triggers immediate abort (never bypasses)
        val captchaRenderer = object : JsDomRenderer {
            override suspend fun renderHtml(url: String): String =
                "<html><title>Just a moment...</title><div class='cf-turnstile'>Verify you are human</div></html>"
        }
        val restrictedAnalyzer = DynamicWebsiteAnalyzer(jsRenderer = captchaRenderer)
        try {
            restrictedAnalyzer.analyzeFetchedResponse(
                validatedUrl = "https://spa.example.org/",
                response = resp,
                robotsPolicy = RobotsPolicy.ALLOW_ALL,
                allowNetworkEnrichment = false
            )
            fail("Expected AccessRestrictedException when post-render DOM contains CAPTCHA")
        } catch (_: AccessRestrictedException) {
            // Expected compliance abort
        }
    }

    @Test
    fun dynamicWebsiteAnalyzer_activatesEmbeddedFallbackOnlyWhenPermittedAndHonestSyncStatus() = runBlocking {
        val emptySpaHtml = """
            <html>
            <head><title>Dynamic App</title></head>
            <body><div id="app"></div><script src="/bundle.js"></script><script src="/v.js"></script><script src="/c.js"></script><script src="/d.js"></script></body>
            </html>
        """.trimIndent()

        val analyzer = DynamicWebsiteAnalyzer(jsRenderer = null)

        // Case 1: Embedding allowed (no X-Frame-Options/CSP restriction) -> recommends EMBEDDED_BROWSER
        val openResp = SafeHttpResponse(
            finalUrl = "https://app.example.org/",
            statusCode = 200,
            contentType = "text/html",
            body = emptySpaHtml,
            headers = emptyMap()
        )
        val embeddedResult = analyzer.analyzeFetchedResponse(
            validatedUrl = "https://app.example.org/",
            response = openResp,
            robotsPolicy = RobotsPolicy.ALLOW_ALL,
            allowNetworkEnrichment = false
        )
        assertTrue(embeddedResult.items.isEmpty())
        assertTrue(embeddedResult.embeddingAllowed)
        assertTrue(embeddedResult.embeddedModeRecommended)
        assertEquals(ExtractionStrategy.EMBEDDED_BROWSER, embeddedResult.extractionStrategy)
        assertEquals(
            WebsiteSyncStatus.SUCCESS,
            WebsiteIntegrationRepository.resolveHonestSyncStatus(
                exactItemCount = 0,
                embeddedActive = true,
                hasWarning = true
            )
        )

        // Case 2: Embedding forbidden via X-Frame-Options: DENY -> refuses embedded fallback & reports NO_CONTENT
        val blockedEmbedResp = openResp.copy(headers = mapOf("x-frame-options" to "DENY"))
        val blockedResult = analyzer.analyzeFetchedResponse(
            validatedUrl = "https://app.example.org/",
            response = blockedEmbedResp,
            robotsPolicy = RobotsPolicy.ALLOW_ALL,
            allowNetworkEnrichment = false
        )
        assertTrue(blockedResult.items.isEmpty())
        assertFalse(blockedResult.embeddingAllowed)
        assertFalse(blockedResult.embeddedModeRecommended)
        assertEquals(
            WebsiteSyncStatus.NO_CONTENT,
            WebsiteIntegrationRepository.resolveHonestSyncStatus(
                exactItemCount = 0,
                embeddedActive = false,
                hasWarning = true
            )
        )
    }
}
