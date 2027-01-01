package com.sonaflow.player.webengine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.ByteArrayInputStream

/**
 * Pure Kotlin interface for optional JavaScript DOM hydration on publicly accessible SPAs.
 * Kept platform-independent so DynamicWebsiteAnalyzer remains 100% JVM-unit-testable.
 */
interface JsDomRenderer {
    suspend fun renderHtml(url: String): String?
}

/**
 * Sandboxed Android WebView DOM renderer used ONLY when:
 * 1. The URL passed UrlSecurityValidator (SSRF protection).
 * 2. robots.txt explicitly permits automated access.
 * 3. Initial HTTP 200 response passed AccessRestrictionDetector (no CAPTCHA/WAF/login/paywall).
 * 4. The page is detected as a pure client-side JS SPA shell with sparse static HTML.
 *
 * The rendered HTML is re-checked by AccessRestrictionDetector before any extraction occurs.
 */
class AndroidPermittedJsDomRenderer(
    private val appContext: Context
) : JsDomRenderer {

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun renderHtml(url: String): String? {
        val safeUrl = runCatching { UrlSecurityValidator.normalizeAndValidateSyntax(url) }.getOrNull()
            ?: return null

        return withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
            withContext(Dispatchers.Main.immediate) {
                var webView: WebView? = null
                try {
                    val pageReady = CompletableDeferred<Boolean>()
                    webView = WebView(appContext.applicationContext).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            javaScriptCanOpenWindowsAutomatically = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            loadsImagesAutomatically = false
                            blockNetworkImage = true
                            cacheMode = WebSettings.LOAD_DEFAULT
                            userAgentString = SafeWebHttpClient.USER_AGENT
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val target = request?.url?.toString().orEmpty()
                                val valid = runCatching {
                                    UrlSecurityValidator.normalizeAndValidateSyntax(target)
                                }.isSuccess
                                return !valid
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val target = request?.url?.toString().orEmpty()
                                if (target.startsWith("data:", ignoreCase = true) ||
                                    target.startsWith("blob:", ignoreCase = true) ||
                                    target == "about:blank"
                                ) {
                                    return null
                                }
                                val valid = runCatching {
                                    UrlSecurityValidator.normalizeAndValidateSyntax(target)
                                }.isSuccess
                                return if (valid) {
                                    null
                                } else {
                                    WebResourceResponse(
                                        "text/plain",
                                        "utf-8",
                                        403,
                                        "Blocked by SSRF guard",
                                        emptyMap(),
                                        ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                            }

                            override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                                if (!finishedUrl.isNullOrBlank() && finishedUrl != "about:blank") {
                                    pageReady.complete(true)
                                }
                            }
                        }
                    }

                    webView.loadUrl(safeUrl)
                    val loaded = withTimeoutOrNull(LOAD_TIMEOUT_MS) { pageReady.await() } ?: false
                    if (!loaded) return@withContext null

                    // Allow client-side JS frameworks (React/Vue/Next/Nuxt) to hydrate DOM
                    delay(HYDRATION_SETTLE_MS)

                    val domDeferred = CompletableDeferred<String?>()
                    webView.evaluateJavascript(
                        "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}catch(e){return '';}})()"
                    ) { rawJson ->
                        val unescaped = decodeJsStringResult(rawJson)
                        domDeferred.complete(unescaped)
                    }
                    withTimeoutOrNull(EVAL_TIMEOUT_MS) { domDeferred.await() }
                } catch (_: Throwable) {
                    null
                } finally {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        runCatching {
                            webView?.stopLoading()
                            webView?.loadUrl("about:blank")
                            webView?.clearHistory()
                            webView?.removeAllViews()
                            webView?.destroy()
                        }
                    }
                }
            }
        }
    }

    private fun decodeJsStringResult(rawJson: String?): String? {
        if (rawJson.isNullOrBlank() || rawJson == "null") return null
        return runCatching {
            JSONArray("[$rawJson]").optString(0).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    companion object {
        private const val TOTAL_TIMEOUT_MS = 8_500L
        private const val LOAD_TIMEOUT_MS = 5_500L
        private const val HYDRATION_SETTLE_MS = 1_200L
        private const val EVAL_TIMEOUT_MS = 1_500L
    }
}
