package com.skyd.downloader.db

import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import com.skyd.fundation.config.buildScopedStorageName


const val DOWNLOAD_FILE_NAME = "Downloader"

// Older debug queues contain absolute paths into the release media library and must not resume.
internal val downloadDatabaseName = buildScopedStorageName(DOWNLOAD_FILE_NAME)

// The Room compiler generates the `actual` implementations.
@Suppress("KotlinNoActualForExpect")
expect object DownloadDatabaseConstructor : RoomDatabaseConstructor<DownloadDatabase> {
    override fun initialize(): DownloadDatabase
}

expect fun DownloadDatabase.Companion.builder(): RoomDatabase.Builder<DownloadDatabase>

@ConstructedBy(DownloadDatabaseConstructor::class)
@Database(
    entities = [DownloadEntity::class, DownloadBatchReceiptEntity::class],
    version = 5,
    exportSchema = true,
)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun downloadBatchReceiptDao(): DownloadBatchReceiptDao

    companion object
}

fun DownloadDatabase.Companion.instance(
    builder: RoomDatabase.Builder<DownloadDatabase>
): DownloadDatabase {
    val migrations = arrayOf(Migration1To2(), Migration2To3(), Migration3To4(), Migration4To5())

    return builder
        .addMigrations(*migrations)
        .build()
}
