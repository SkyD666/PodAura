package com.skyd.fundation.config

import com.skyd.fundation.BuildKonfig
import com.skyd.fundation.util.Directories
import com.skyd.fundation.util.ensureDirectoryExists
import com.skyd.fundation.util.joinPath
import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
actual val usesSeparateDebugStorage: Boolean = Platform.isDebugBinary

internal fun managedStorageDirectory(name: String): String =
    joinPath(Directories.applicationSupport, BuildKonfig.packageName, buildScopedStorageName(name))
        .ensureDirectoryExists()

val Const.DB_DIR: String
    get() = managedStorageDirectory("Database")
actual val Const.FEED_ICON_DIR: String
    get() = managedStorageDirectory("Pictures/FeedIcon")

val Const.DATA_STORE_DIR: String
    get() = managedStorageDirectory("DataStore")
