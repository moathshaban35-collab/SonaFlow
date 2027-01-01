# SonaFlow (v2.2.0)

Native Android (Kotlin + Media3 ExoPlayer + Room + WorkManager) Arabic RTL dark-mode YouTube music/video player with a **Dynamic Website Integration System**.

## Core Features

### 1. Dynamic Website Integration System (`v2.2.0`)
Paste any public website URL inside **المواقع (Add Website)** to automatically analyze, classify, integrate, and synchronize it as an independent dedicated section inside SonaFlow:
- **Zero Hardcoded Templates — Multi-Strategy Extraction Engine:**
  - Official **WordPress REST API** discovery (`<link rel="https://api.w.org/">` -> categories, posts, pagination, live search)
  - **RSS 2.0 / Atom 1.0 / Media-RSS** discovery & direct feed parsing (including authorized audio/video enclosures)
  - **Schema.org JSON-LD** (`@graph`, `ItemList`, `NewsArticle`, `Article`, `BlogPosting`, `Product`, `Offer`, `Movie`, `TVSeries`, `VideoObject`, `Course`, `LearningResource`)
  - **OpenGraph & Adaptive Semantic HTML5** DOM clustering, navigation category discovery, and `rel="next"` pagination
- **Automatic Section Type & Layout Selection:**
  - Automatically classifies websites into **News**, **Blog/Articles**, **Media/Video**, **Shopping/Products**, **Education**, or **General**, adapting between 2-column visual/product grids and editorial list layouts.
- **Native Content Detail Pages & Internal Navigation:**
  - Renders full article paragraphs, hero images, galleries, metadata badges (price, rating, duration, category, author, date), related internal link navigation with back-stack history, and direct in-app ExoPlayer playback for legally authorized open HTML5 `<video>`/`<audio>` streams, RSS media enclosures, and official YouTube embeds.
- **Dynamic Synchronization & Management Dashboard:**
  - Room v3 persistence (`MIGRATION_2_3`) with SHA-256 deduplication and diffing (`WebsiteSyncDiffEngine`), manual per-site/global sync, edit/reconnect/delete, connection/sync status indicators, and periodic 6-hour background synchronization via `WorkManager` (`WebsiteSyncWorker`).
- **Security & Compliance by Design:**
  - **SSRF Protection (`UrlSecurityValidator` + `SafeWebHttpClient`):** Only `http`/`https` without embedded credentials; rejects localhost, RFC1918 private IPs, CGNAT, cloud metadata (`169.254.169.254`), IPv6 loopback/ULA/link-local, IPv4-mapped IPv6 private ranges; validates DNS resolution at socket level and re-validates every HTTP redirect hop (max 5 hops) with bounded body reads.
  - **RFC 9309 `robots.txt` Compliance (`RobotsTxtChecker`):** Fetches and enforces `User-agent`, `Allow`, `Disallow`, wildcards, and `$` rules before crawling paths.
  - **Strict Access-Control Respect (`AccessRestrictionDetector`):** Detects HTTP `401/402/403/429/451`, CAPTCHAs/Cloudflare challenges, paywalls, and login walls — stops gracefully without attempting to bypass protections.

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

1. Download the signed release APK from `releases/SonaFlow-v2.2.0-release-signed.apk` (or build locally at `app/build/outputs/apk/release/app-release.apk`).
2. Transfer/open the `.apk` on your Android 8.0+ (`minSdk 26`) device and allow installing from unknown sources when prompted.
3. Open **SonaFlow** and tap **«المواقع»** in the top bar to paste any public website URL and generate its dedicated section automatically.
