package com.skyd.downloader.db

import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.DB_DIR
import com.skyd.fundation.util.joinPath

actual fun DownloadDatabase.Companion.builder(): RoomDatabase.Builder<DownloadDatabase> {
    val dbPath = joinPath(Const.DB_DIR, downloadDatabaseName)
    return Room.databaseBuilder<DownloadDatabase>(
        name = dbPath,
    ).setDriver(BundledSQLiteDriver())
}
