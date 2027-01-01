package com.sonaflow.player.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        FavoriteEntity::class,
        HistoryEntity::class,
        DownloadEntity::class,
        SubscriptionEntity::class,
        SearchSignalEntity::class,
        CachedFeedEntity::class,
        WebsiteEntity::class,
        WebsiteItemEntity::class,
        WebsiteSyncLogEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class SonaFlowDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun historyDao(): HistoryDao
    abstract fun downloadDao(): DownloadDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun searchSignalDao(): SearchSignalDao
    abstract fun cachedFeedDao(): CachedFeedDao
    abstract fun websiteDao(): WebsiteDao
    abstract fun websiteItemDao(): WebsiteItemDao
    abstract fun websiteSyncLogDao(): WebsiteSyncLogDao

    companion object {
        @Volatile
        private var INSTANCE: SonaFlowDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE favorites ADD COLUMN channelUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE favorites ADD COLUMN channelAvatarUrl TEXT NOT NULL DEFAULT ''")

                db.execSQL("ALTER TABLE history ADD COLUMN channelUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE history ADD COLUMN channelAvatarUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE history ADD COLUMN watchedSeconds INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE history ADD COLUMN completionRatio REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE history ADD COLUMN watchCount INTEGER NOT NULL DEFAULT 1")

                db.execSQL("ALTER TABLE downloads ADD COLUMN channelUrl TEXT NOT NULL DEFAULT ''")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `subscriptions` (
                        `channelUrl` TEXT NOT NULL,
                        `channelName` TEXT NOT NULL,
                        `avatarUrl` TEXT NOT NULL,
                        `bannerUrl` TEXT NOT NULL,
                        `subscriberCount` INTEGER NOT NULL,
                        `subscribedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`channelUrl`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `search_signals` (
                        `queryNormalized` TEXT NOT NULL,
                        `displayQuery` TEXT NOT NULL,
                        `searchCount` INTEGER NOT NULL,
                        `lastSearchedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`queryNormalized`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_feeds` (
                        `cacheKey` TEXT NOT NULL,
                        `jsonPayload` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `integrated_websites` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `canonicalBaseUrl` TEXT NOT NULL,
                        `faviconUrl` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `contentType` TEXT NOT NULL,
                        `extractionMethod` TEXT NOT NULL,
                        `connectionStatus` TEXT NOT NULL,
                        `syncStatus` TEXT NOT NULL,
                        `itemCount` INTEGER NOT NULL,
                        `categoriesJson` TEXT NOT NULL,
                        `feedUrl` TEXT NOT NULL,
                        `apiBaseUrl` TEXT NOT NULL,
                        `nextPageUrl` TEXT NOT NULL,
                        `robotsAllowed` INTEGER NOT NULL,
                        `lastSyncedAt` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `website_items` (
                        `id` TEXT NOT NULL,
                        `websiteId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `fullContent` TEXT NOT NULL,
                        `imageUrl` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `author` TEXT NOT NULL,
                        `publishedAtText` TEXT NOT NULL,
                        `publishedAtMs` INTEGER NOT NULL,
                        `priceText` TEXT NOT NULL,
                        `ratingText` TEXT NOT NULL,
                        `durationText` TEXT NOT NULL,
                        `mediaUrl` TEXT NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `relatedLinksJson` TEXT NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `isDetailFetched` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        `fetchedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`websiteId`) REFERENCES `integrated_websites`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_website_items_websiteId` ON `website_items` (`websiteId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_website_items_websiteId_category` ON `website_items` (`websiteId`, `category`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_website_items_websiteId_url` ON `website_items` (`websiteId`, `url`)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE integrated_websites ADD COLUMN lastSuccessfulSyncAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE integrated_websites ADD COLUMN embeddedModeActive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE integrated_websites ADD COLUMN embeddingAllowed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE integrated_websites ADD COLUMN extractionStatus TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE integrated_websites ADD COLUMN availableFeaturesJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `website_sync_logs` (
                        `id` TEXT NOT NULL,
                        `websiteId` TEXT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `methodUsed` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `addedCount` INTEGER NOT NULL,
                        `updatedCount` INTEGER NOT NULL,
                        `removedCount` INTEGER NOT NULL,
                        `totalItems` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `diagnosticMessage` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`websiteId`) REFERENCES `integrated_websites`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_website_sync_logs_websiteId_timestampMs` ON `website_sync_logs` (`websiteId`, `timestampMs`)")
            }
        }

        fun getInstance(context: Context): SonaFlowDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SonaFlowDatabase::class.java,
                    "sonaflow.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
