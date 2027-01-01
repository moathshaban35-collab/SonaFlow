# SonaFlow (v2.3.0)

Native Android (Kotlin + Media3 ExoPlayer + Room + WorkManager) Arabic RTL dark-mode YouTube music/video player with a general-purpose **Dynamic Website Integration Engine** for legitimate public websites.

## Core Features

### 1. Dynamic Website Integration Engine (`v2.3.0`)
Paste any public website URL inside **المواقع (Add Website)** to automatically analyze, classify, integrate, and synchronize it as an independent dedicated section inside SonaFlow:
- **Zero Hardcoded Templates — Multi-Method Extraction & Intelligent Fallback Pipeline:**
  - **Method A — Official APIs:** Automatic **WordPress REST API** discovery (`<link rel="https://api.w.org/">` -> categories, posts, pagination, live search)
  - **Method B — Feeds & XML Sitemaps:** **RSS 2.0 / Atom 1.0 / Media-RSS** discovery + **XML Sitemap** (`<urlset>` & `<sitemapindex>`) discovery from `robots.txt` `Sitemap:` directives and `/sitemap.xml`
  - **Method C — Structured Metadata & Semantic HTML:** **Schema.org JSON-LD** (`@graph`, `ItemList`, `NewsArticle`, `Article`, `BlogPosting`, `Product`, `Offer`, `Movie`, `TVSeries`, `VideoObject`, `Course`, `LearningResource`, `TechArticle`), OpenGraph, adaptive HTML5 clustering, navigation categories, and `rel="next"` pagination
  - **Method D — Permitted JavaScript SPA Rendering (`PermittedJsDomRenderer`):** Sandboxed offscreen DOM hydration strictly for public HTTP 200, `robots.txt`-allowed SPA shells (with SSRF interception and mandatory post-render `AccessRestrictionDetector` re-check)
  - **Method E — Embedded Website Mode Fallback:** Hardened in-app browser fallback activated **only** when `EmbeddingPolicyChecker` verifies HTTP 200, no access restrictions, and no prohibitive `X-Frame-Options` (`DENY`/`SAMEORIGIN`) or `CSP frame-ancestors` policy, with SSRF URL validation on every navigation
- **Automatic Content Type & Adaptive Layout Selection:**
  - Classifies websites into **News**, **Blog/Articles**, **Documentation (`التوثيق والمراجع`)**, **Education**, **Shopping/Products**, **Media/Video**, or **General**, adapting between 2-column visual/product grids and editorial list layouts.
- **Native Content Detail Pages & Internal Navigation:**
  - Renders full readable paragraphs, hero images, galleries, metadata badges (price, rating, duration, category, author, date), internal related-page navigation with back-stack history, and direct in-app ExoPlayer playback for legally authorized open HTML5 `<video>`/`<audio>` streams, RSS media enclosures, and official YouTube embeds.
- **Dynamic Synchronization, Honest Diagnostics & Sync Logs (Room v4 `MIGRATION_3_4`):**
  - SHA-256 deduplication and diffing (`WebsiteSyncDiffEngine`), manual per-site/global sync, periodic 6-hour `WorkManager` sync (`WebsiteSyncWorker`), persistent per-website **Sync Logs (`website_sync_logs`)** accessible directly from the dashboard, separate tracking of last successful sync timestamp, available-features badges, and honest status validation (never marking `SUCCESS` when 0 items and no embedded mode are available).
- **Security & Compliance by Design:**
  - **SSRF Protection (`UrlSecurityValidator` + `SafeWebHttpClient`):** Only `http`/`https` without embedded credentials; blocks localhost, RFC1918 private IPs, CGNAT, cloud metadata (`169.254.169.254`), IPv6 loopback/ULA/link-local, IPv4-mapped IPv6 private ranges; validates DNS at socket level and re-validates every redirect hop (max 5 hops) and WebView navigation.
  - **Accurate RFC 9309 `robots.txt` Compliance (`RobotsTxtChecker`):** Evaluates `User-agent`, `Allow`, `Disallow`, wildcards, and `$` rules while cleanly distinguishing explicit `robots.txt` rules from HTTP `401`/`403`/`429` server/WAF responses.
  - **Strict Access-Control Respect (`AccessRestrictionDetector` + `EmbeddingPolicyChecker`):** Detects HTTP `401/402/403/429/451`, CAPTCHAs/Cloudflare challenges, paywalls, login walls, and embedding restrictions — reports actionable diagnostics without ever bypassing protections.

### 2. Existing SonaFlow Player Features (Preserved 100%)
- Native Media3 `ExoPlayer` + `PlayerView` (`useController = false`) with zero YouTube WebView UI
- Dual UI Mode Switcher (**Spotify Mode** & **YouTube Watch Mode**) without interrupting playback
- In-player & In-fullscreen Quality Picker (`Auto`, `1080p`, `720p`, `480p`, `360p`, `240p`, `144p`, `Audio Only`)
- 3-State Loop/Repeat (`OFF` -> `ONE` -> `ALL`), Double-Tap Left/Right Seek (`5s/10s/15s`), and Fixed LTR Fullscreen SeekBar
- Native YouTube Comments + Pagination + Expandable Replies
- On-device Recommendation Engine, Local Subscriptions Feed, Full Channel Browsing with infinite scroll
- Offline Video (native `MediaMuxer` HD muxing) & Audio Downloads, Picture-in-Picture (PiP), and Background Audio `MediaSessionService`

---

## Requirements & Setup

- **JDK 17** (or JDK 21 with Java 17 target)
- **Android SDK** (`compileSdk = 34`, `minSdk = 26`, `targetSdk = 34`)
- No external API keys are required.

### Build & Run from Source

```bash
git clone https://github.com/moathshaban35-collab/SonaFlow.git
cd SonaFlow

# Run all unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Build R8-optimized release APK (uses debug signing if no custom keystore env vars are set)
./gradlew assembleRelease
```

### Optional Environment Variables (For Custom Release Signing)

Never commit `.jks` keystores or passwords to version control. To sign a release build with your own keystore:

```bash
export SONAFLOW_KEYSTORE_PATH="/path/to/your-release.jks"
export SONAFLOW_KEY_ALIAS="your-key-alias"
export SONAFLOW_STORE_PASS="your-store-password"
export SONAFLOW_KEY_PASS="your-key-password"
./gradlew assembleRelease
```

### Installing the APK on Android

1. Download the signed release APK from `releases/SonaFlow-v2.3.0-release-signed.apk` (or build locally at `app/build/outputs/apk/release/app-release.apk`).
2. Transfer/open the `.apk` on your Android 8.0+ (`minSdk 26`) device and allow installing from unknown sources when prompted.
3. Open **SonaFlow** and tap **«المواقع»** in the top bar to paste any public website URL and generate its dedicated section automatically.
