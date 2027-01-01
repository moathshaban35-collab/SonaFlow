package com.sonaflow.player.webengine

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.sonaflow.player.data.db.SonaFlowDatabase
import com.sonaflow.player.data.db.WebsiteEntity
import com.sonaflow.player.data.db.WebsiteItemEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

data class SyncDiffReport(
    val addedCount: Int,
    val updatedCount: Int,
    val removedCount: Int,
    val itemsToUpsert: List<WebsiteItemEntity>,
    val idsToDelete: List<String>
)

/**
 * Pure deterministic diffing & deduplication engine for Website Synchronization.
 * Detects new items, updated items (via SHA-256 content hash), and removed items
 * while preserving cached detail-page content and avoiding duplicates.
 */
object WebsiteSyncDiffEngine {

    fun computeWebsiteId(canonicalBaseUrl: String): String =
        sha256(canonicalBaseUrl.trim().lowercase(Locale.US).trimEnd('/')).take(24)

    fun computeItemId(websiteId: String, itemUrl: String): String =
        sha256("$websiteId|${itemUrl.trim().trimEnd('/')}").take(32)

    fun computeContentHash(item: ExtractedWebsiteItem): String {
        val raw = listOf(
            item.title.trim(),
            item.summary.trim(),
            item.imageUrl.trim(),
            item.category.trim(),
            item.priceText.trim(),
            item.ratingText.trim(),
            item.durationText.trim(),
            item.mediaUrl.trim()
        ).joinToString("|")
        return sha256(raw).take(24)
    }

    fun diff(
        websiteId: String,
        existingItems: List<WebsiteItemEntity>,
        incomingItems: List<ExtractedWebsiteItem>,
        pruneRemoved: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): SyncDiffReport {
        val existingById = existingItems.associateBy { it.id }
        val dedupedIncoming = incomingItems.distinctBy { it.url.trim().trimEnd('/') }
        val seenIds = mutableSetOf<String>()

        val toUpsert = mutableListOf<WebsiteItemEntity>()
        var added = 0
        var updated = 0

        for (inc in dedupedIncoming) {
            val id = computeItemId(websiteId, inc.url)
            seenIds.add(id)
            val newHash = computeContentHash(inc)
            val prev = existingById[id]

            if (prev == null) {
                added++
                toUpsert.add(
                    WebsiteItemEntity(
                        id = id,
                        websiteId = websiteId,
                        title = inc.title,
                        url = inc.url,
                        summary = inc.summary,
                        fullContent = inc.fullContent,
                        imageUrl = inc.imageUrl,
                        category = inc.category,
                        author = inc.author,
                        publishedAtText = inc.publishedAtText,
                        publishedAtMs = inc.publishedAtMs,
                        priceText = inc.priceText,
                        ratingText = inc.ratingText,
                        durationText = inc.durationText,
                        mediaUrl = inc.mediaUrl,
                        mediaType = inc.mediaType,
                        relatedLinksJson = WebsiteJsonCodec.encodeRelatedLinks(inc.relatedLinks),
                        contentHash = newHash,
                        isDetailFetched = inc.isDetailComplete,
                        updatedAtMs = nowMs,
                        fetchedAtMs = nowMs
                    )
                )
            } else if (prev.contentHash != newHash || (inc.fullContent.length > prev.fullContent.length)) {
                updated++
                toUpsert.add(
                    prev.copy(
                        title = inc.title.ifBlank { prev.title },
                        summary = inc.summary.ifBlank { prev.summary },
                        fullContent = if (inc.fullContent.length >= prev.fullContent.length) inc.fullContent else prev.fullContent,
                        imageUrl = inc.imageUrl.ifBlank { prev.imageUrl },
                        category = inc.category.ifBlank { prev.category },
                        author = inc.author.ifBlank { prev.author },
                        publishedAtText = inc.publishedAtText.ifBlank { prev.publishedAtText },
                        publishedAtMs = if (inc.publishedAtMs > 0L) inc.publishedAtMs else prev.publishedAtMs,
                        priceText = inc.priceText.ifBlank { prev.priceText },
                        ratingText = inc.ratingText.ifBlank { prev.ratingText },
                        durationText = inc.durationText.ifBlank { prev.durationText },
                        mediaUrl = inc.mediaUrl.ifBlank { prev.mediaUrl },
                        mediaType = inc.mediaType.ifBlank { prev.mediaType },
                        contentHash = newHash,
                        isDetailFetched = prev.isDetailFetched || inc.isDetailComplete,
                        updatedAtMs = nowMs
                    )
                )
            }
        }

        val idsToDelete = if (pruneRemoved && dedupedIncoming.size >= 3) {
            existingItems
                .filter { it.id !in seenIds && !it.isDetailFetched }
                .map { it.id }
        } else {
            emptyList()
        }

        return SyncDiffReport(
            addedCount = added,
            updatedCount = updated,
            removedCount = idsToDelete.size,
            itemsToUpsert = toUpsert,
            idsToDelete = idsToDelete
        )
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }
}

class WebsiteIntegrationRepository(
    private val context: Context,
    private val database: SonaFlowDatabase,
    val analyzer: DynamicWebsiteAnalyzer = DynamicWebsiteAnalyzer()
) {
    private val websiteDao get() = database.websiteDao()
    private val itemDao get() = database.websiteItemDao()

    fun observeWebsites(): Flow<List<WebsiteEntity>> = websiteDao.observeAll()

    fun observeItemsForWebsite(websiteId: String): Flow<List<WebsiteItemEntity>> =
        itemDao.observeForWebsite(websiteId)

    suspend fun getWebsiteById(websiteId: String): WebsiteEntity? = withContext(Dispatchers.IO) {
        websiteDao.getById(websiteId)
    }

    /**
     * Connects to a URL, validates SSRF & robots.txt, analyzes structure & content type,
     * creates/updates the dedicated Website section in Room, and schedules background sync.
     */
    suspend fun addAndAnalyzeWebsite(
        rawUrl: String,
        customName: String? = null,
        onStage: (suspend (String) -> Unit)? = null
    ): WebsiteEntity = withContext(Dispatchers.IO) {
        val validatedUrl = UrlSecurityValidator.normalizeAndValidateSyntax(rawUrl)
        val canonicalBase = UrlSecurityValidator.extractCanonicalBaseUrl(validatedUrl)
        val websiteId = WebsiteSyncDiffEngine.computeWebsiteId(canonicalBase)
        val existing = websiteDao.getById(websiteId)

        try {
            val analysis = analyzer.analyzeWebsite(validatedUrl, onStage)
            val now = System.currentTimeMillis()
            val finalName = customName?.trim()?.takeIf { it.isNotBlank() } ?: analysis.name
            val resolvedId = WebsiteSyncDiffEngine.computeWebsiteId(analysis.canonicalBaseUrl)
            val prevRecord = websiteDao.getById(resolvedId) ?: existing
            val existingItems = itemDao.getForWebsiteOnce(resolvedId)

            val diff = WebsiteSyncDiffEngine.diff(
                websiteId = resolvedId,
                existingItems = existingItems,
                incomingItems = analysis.items,
                pruneRemoved = true,
                nowMs = now
            )

            val totalCountAfterDiff = (existingItems.size - diff.removedCount + diff.addedCount).coerceAtLeast(diff.itemsToUpsert.size)
            val entity = WebsiteEntity(
                id = resolvedId,
                name = finalName,
                url = analysis.inputUrl,
                canonicalBaseUrl = analysis.canonicalBaseUrl,
                faviconUrl = analysis.faviconUrl,
                description = analysis.description,
                contentType = analysis.contentType.code,
                extractionMethod = analysis.extractionStrategy.code,
                connectionStatus = WebsiteConnectionStatus.CONNECTED.code,
                syncStatus = if (analysis.warningMessage == null) WebsiteSyncStatus.SUCCESS.code else WebsiteSyncStatus.PARTIAL.code,
                itemCount = totalCountAfterDiff,
                categoriesJson = WebsiteJsonCodec.encodeCategories(analysis.categories),
                feedUrl = analysis.feedUrl.orEmpty(),
                apiBaseUrl = analysis.apiBaseUrl.orEmpty(),
                nextPageUrl = analysis.nextPageUrl.orEmpty(),
                robotsAllowed = analysis.robotsAllowed,
                lastSyncedAt = now,
                lastError = analysis.warningMessage,
                createdAt = prevRecord?.createdAt ?: now
            )

            websiteDao.upsert(entity)
            if (diff.itemsToUpsert.isNotEmpty()) {
                itemDao.upsertAll(diff.itemsToUpsert)
            }
            if (diff.idsToDelete.isNotEmpty()) {
                itemDao.deleteByIds(resolvedId, diff.idsToDelete)
            }
            val exactCount = itemDao.countForWebsite(resolvedId)
            val finalEntity = entity.copy(itemCount = exactCount)
            websiteDao.upsert(finalEntity)

            schedulePeriodicSync()
            finalEntity
        } catch (e: UnsafeUrlException) {
            // Never persist unsafe/SSRF URLs
            throw e
        } catch (e: AccessRestrictedException) {
            val now = System.currentTimeMillis()
            val fallbackName = customName?.trim()?.takeIf { it.isNotBlank() }
                ?: canonicalBase.removePrefix("https://").removePrefix("http://")
            val restrictedEntity = (existing ?: WebsiteEntity(
                id = websiteId,
                name = fallbackName,
                url = validatedUrl,
                canonicalBaseUrl = canonicalBase,
                faviconUrl = "$canonicalBase/favicon.ico",
                createdAt = now
            )).copy(
                connectionStatus = WebsiteConnectionStatus.RESTRICTED.code,
                syncStatus = WebsiteSyncStatus.FAILED.code,
                robotsAllowed = !e.message.orEmpty().contains("robots.txt", ignoreCase = true),
                lastSyncedAt = now,
                lastError = e.message
            )
            websiteDao.upsert(restrictedEntity)
            throw e
        } catch (e: Exception) {
            if (existing != null) {
                websiteDao.updateStatus(
                    id = existing.id,
                    connectionStatus = WebsiteConnectionStatus.ERROR.code,
                    syncStatus = WebsiteSyncStatus.FAILED.code,
                    error = e.message ?: "تعذر الاتصال بالموقع"
                )
            }
            throw e
        }
    }

    suspend fun syncWebsite(websiteId: String): SyncDiffReport = withContext(Dispatchers.IO) {
        val site = websiteDao.getById(websiteId)
            ?: throw IllegalArgumentException("الموقع غير موجود")

        websiteDao.updateStatus(
            id = site.id,
            connectionStatus = WebsiteConnectionStatus.SYNCING.code,
            syncStatus = WebsiteSyncStatus.SYNCING.code,
            error = null
        )

        try {
            val analysis = analyzer.analyzeWebsite(site.url)
            val now = System.currentTimeMillis()
            val existingItems = itemDao.getForWebsiteOnce(site.id)
            val diff = WebsiteSyncDiffEngine.diff(
                websiteId = site.id,
                existingItems = existingItems,
                incomingItems = analysis.items,
                pruneRemoved = true,
                nowMs = now
            )

            if (diff.itemsToUpsert.isNotEmpty()) {
                itemDao.upsertAll(diff.itemsToUpsert)
            }
            if (diff.idsToDelete.isNotEmpty()) {
                itemDao.deleteByIds(site.id, diff.idsToDelete)
            }
            val exactCount = itemDao.countForWebsite(site.id)

            websiteDao.upsert(
                site.copy(
                    canonicalBaseUrl = analysis.canonicalBaseUrl,
                    faviconUrl = analysis.faviconUrl.ifBlank { site.faviconUrl },
                    description = analysis.description.ifBlank { site.description },
                    contentType = analysis.contentType.code,
                    extractionMethod = analysis.extractionStrategy.code,
                    connectionStatus = WebsiteConnectionStatus.CONNECTED.code,
                    syncStatus = if (analysis.warningMessage == null) WebsiteSyncStatus.SUCCESS.code else WebsiteSyncStatus.PARTIAL.code,
                    itemCount = exactCount,
                    categoriesJson = WebsiteJsonCodec.encodeCategories(analysis.categories),
                    feedUrl = analysis.feedUrl.orEmpty(),
                    apiBaseUrl = analysis.apiBaseUrl.orEmpty(),
                    nextPageUrl = analysis.nextPageUrl.orEmpty(),
                    robotsAllowed = analysis.robotsAllowed,
                    lastSyncedAt = now,
                    lastError = analysis.warningMessage
                )
            )
            diff
        } catch (e: AccessRestrictedException) {
            websiteDao.updateStatus(
                id = site.id,
                connectionStatus = WebsiteConnectionStatus.RESTRICTED.code,
                syncStatus = WebsiteSyncStatus.FAILED.code,
                error = e.message
            )
            throw e
        } catch (e: Exception) {
            websiteDao.updateStatus(
                id = site.id,
                connectionStatus = WebsiteConnectionStatus.ERROR.code,
                syncStatus = WebsiteSyncStatus.FAILED.code,
                error = e.message ?: "تعذر الاتصال بالموقع أثناء المزامنة"
            )
            throw e
        }
    }

    suspend fun syncAllWebsites(): Int = withContext(Dispatchers.IO) {
        val sites = websiteDao.getAllOnce()
        var succeeded = 0
        for (site in sites) {
            runCatching {
                syncWebsite(site.id)
                succeeded++
            }
        }
        succeeded
    }

    suspend fun loadCategoryOrNextPage(
        website: WebsiteEntity,
        pageUrl: String,
        categoryName: String = "",
        updateWebsiteNextPage: Boolean = false
    ): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val (incoming, nextUrl) = analyzer.fetchCategoryOrPage(
            pageUrl = pageUrl,
            categoryName = categoryName,
            apiBaseUrl = website.apiBaseUrl
        )
        val existing = itemDao.getForWebsiteOnce(website.id)
        val diff = WebsiteSyncDiffEngine.diff(
            websiteId = website.id,
            existingItems = existing,
            incomingItems = incoming,
            pruneRemoved = false
        )
        if (diff.itemsToUpsert.isNotEmpty()) {
            itemDao.upsertAll(diff.itemsToUpsert)
        }
        val exactCount = itemDao.countForWebsite(website.id)
        websiteDao.upsert(
            website.copy(
                itemCount = exactCount,
                nextPageUrl = if (updateWebsiteNextPage) nextUrl.orEmpty() else website.nextPageUrl
            )
        )
        diff.addedCount to nextUrl
    }

    suspend fun searchLiveAndPersist(
        website: WebsiteEntity,
        query: String
    ): List<WebsiteItemEntity> = withContext(Dispatchers.IO) {
        if (website.apiBaseUrl.isBlank()) return@withContext emptyList()
        val found = analyzer.searchWordPressLive(website.apiBaseUrl, query)
        if (found.isEmpty()) return@withContext emptyList()
        val existing = itemDao.getForWebsiteOnce(website.id)
        val diff = WebsiteSyncDiffEngine.diff(
            websiteId = website.id,
            existingItems = existing,
            incomingItems = found,
            pruneRemoved = false
        )
        if (diff.itemsToUpsert.isNotEmpty()) {
            itemDao.upsertAll(diff.itemsToUpsert)
            val exactCount = itemDao.countForWebsite(website.id)
            websiteDao.upsert(website.copy(itemCount = exactCount))
        }
        diff.itemsToUpsert
    }

    suspend fun loadOrFetchDetail(
        websiteId: String,
        itemUrl: String,
        forceRefresh: Boolean = false
    ): WebsiteDetailResult = withContext(Dispatchers.IO) {
        val existing = itemDao.getByUrl(websiteId, itemUrl)
        val now = System.currentTimeMillis()
        if (!forceRefresh &&
            existing != null &&
            existing.isDetailFetched &&
            existing.fullContent.isNotBlank() &&
            (now - existing.updatedAtMs) < DETAIL_CACHE_TTL_MS
        ) {
            return@withContext WebsiteDetailResult(
                url = existing.url,
                title = existing.title,
                bodyParagraphs = existing.fullContent.split("\n\n").filter { it.isNotBlank() },
                heroImageUrl = existing.imageUrl,
                galleryImages = listOfNotNull(existing.imageUrl.takeIf { it.isNotBlank() }),
                author = existing.author,
                publishedAtText = existing.publishedAtText,
                category = existing.category,
                priceText = existing.priceText,
                ratingText = existing.ratingText,
                durationText = existing.durationText,
                mediaUrl = existing.mediaUrl,
                mediaType = existing.mediaType,
                relatedLinks = WebsiteJsonCodec.decodeRelatedLinks(existing.relatedLinksJson)
            )
        }

        val detail = analyzer.fetchItemDetail(itemUrl)
        val mergedBody = detail.bodyParagraphs.joinToString("\n\n")
        val id = existing?.id ?: WebsiteSyncDiffEngine.computeItemId(websiteId, detail.url)
        val updatedEntity = (existing ?: WebsiteItemEntity(
            id = id,
            websiteId = websiteId,
            title = detail.title,
            url = detail.url
        )).copy(
            title = detail.title.ifBlank { existing?.title.orEmpty() },
            summary = detail.bodyParagraphs.firstOrNull()?.take(280) ?: existing?.summary.orEmpty(),
            fullContent = mergedBody,
            imageUrl = detail.heroImageUrl.ifBlank { existing?.imageUrl.orEmpty() },
            author = detail.author.ifBlank { existing?.author.orEmpty() },
            publishedAtText = detail.publishedAtText.ifBlank { existing?.publishedAtText.orEmpty() },
            category = detail.category.ifBlank { existing?.category.orEmpty() },
            priceText = detail.priceText.ifBlank { existing?.priceText.orEmpty() },
            ratingText = detail.ratingText.ifBlank { existing?.ratingText.orEmpty() },
            durationText = detail.durationText.ifBlank { existing?.durationText.orEmpty() },
            mediaUrl = detail.mediaUrl.ifBlank { existing?.mediaUrl.orEmpty() },
            mediaType = detail.mediaType.ifBlank { existing?.mediaType.orEmpty() },
            relatedLinksJson = WebsiteJsonCodec.encodeRelatedLinks(detail.relatedLinks),
            isDetailFetched = true,
            updatedAtMs = now
        )
        itemDao.upsert(updatedEntity)
        detail
    }

    suspend fun editWebsite(
        websiteId: String,
        newName: String,
        newUrl: String
    ): WebsiteEntity = withContext(Dispatchers.IO) {
        val current = websiteDao.getById(websiteId)
            ?: throw IllegalArgumentException("الموقع غير موجود")
        val safeUrl = UrlSecurityValidator.normalizeAndValidateSyntax(newUrl)
        val cleanName = newName.trim().ifBlank { current.name }
        websiteDao.updateNameAndUrl(websiteId, cleanName, safeUrl)
        if (!safeUrl.equals(current.url, ignoreCase = true)) {
            syncWebsite(websiteId)
        }
        websiteDao.getById(websiteId) ?: current.copy(name = cleanName, url = safeUrl)
    }

    suspend fun deleteWebsite(websiteId: String) = withContext(Dispatchers.IO) {
        websiteDao.deleteById(websiteId)
    }

    fun schedulePeriodicSync() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<WebsiteSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    companion object {
        private const val UNIQUE_SYNC_WORK_NAME = "sonaflow_periodic_website_sync"
        private const val DETAIL_CACHE_TTL_MS = 6 * 60 * 60 * 1000L
    }
}
