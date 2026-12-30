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
        CachedFeedEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class SonaFlowDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun historyDao(): HistoryDao
    abstract fun downloadDao(): DownloadDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun searchSignalDao(): SearchSignalDao
    abstract fun cachedFeedDao(): CachedFeedDao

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

        fun getInstance(context: Context): SonaFlowDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SonaFlowDatabase::class.java,
                    "sonaflow.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
