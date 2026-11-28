package com.skyd.fundation.config

import java.io.File

actual val usesSeparateDebugStorage: Boolean =
    Const::class.java.getResource("/META-INF/podaura-release") == null

val Const.DB_DIR: String
    get() = File(appDirectories.dataDir, buildScopedStorageName("Database")).path
val Const.DATA_STORE_DIR: String
    get() = File(appDirectories.dataDir, buildScopedStorageName("DataStore")).path
actual val Const.FEED_ICON_DIR: String
    get() = File(appDirectories.dataDir, buildScopedStorageName("Pictures/FeedIcon"))
        .apply { if (!exists()) mkdirs() }.path
actual val Const.MPV_CACHE_DIR: String
    get() = File(appDirectories.dataDir, "Mpv/Cache")
        .apply { if (!exists()) mkdirs() }.path
actual val Const.MPV_CONFIG_DIR: String
    get() = File(appDirectories.dataDir, "Mpv/Config")
        .apply { if (!exists()) mkdirs() }.path
actual val Const.VIDEO_DIR: String
    get() = File(appDirectories.dataDir, buildScopedStorageName("Video"))
        .apply { if (!exists()) mkdirs() }.path
actual val Const.DEFAULT_FILE_PICKER_PATH: String
    get() = appDirectories.homeDir
actual val Const.TEMP_PICTURES_DIR: String
    get() = File(appDirectories.cacheDir, "Pictures")
        .apply { if (!exists()) mkdirs() }.path
actual val Const.PICTURES_DIR: String
    get() = File(
        appDirectories.homeDir + File.separator + "Pictures",
        "PodAura"
    ).apply { if (!exists()) mkdirs() }.path
actual val Const.MPV_FONT_DIR: String
    get() = File(MPV_CONFIG_DIR, "Font").apply { if (!exists()) mkdirs() }.path
