package com.skyd.downloader.db

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.skyd.downloader.db.DownloadEntity.Companion.AUTOMATIC_COLUMN
import com.skyd.downloader.db.DownloadEntity.Companion.BATCH_ID_COLUMN
import com.skyd.downloader.db.DownloadEntity.Companion.EXCLUSIVE_TARGET_COLUMN
import com.skyd.downloader.db.DownloadEntity.Companion.TABLE_NAME

class Migration4To5 : Migration(4, 5) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "ALTER TABLE `$TABLE_NAME` ADD COLUMN `$AUTOMATIC_COLUMN` INTEGER NOT NULL DEFAULT 0"
        )
        connection.execSQL(
            "ALTER TABLE `$TABLE_NAME` ADD COLUMN `$EXCLUSIVE_TARGET_COLUMN` INTEGER NOT NULL DEFAULT 0"
        )
        // Only batch downloads used per-task staging files in v4.
        connection.execSQL(
            "UPDATE `$TABLE_NAME` SET `$EXCLUSIVE_TARGET_COLUMN` = 1 WHERE `$BATCH_ID_COLUMN` IS NOT NULL"
        )
    }
}
