package com.skyd.fundation.config

import com.skyd.fundation.BuildKonfig
import com.skyd.fundation.util.Directories
import com.skyd.fundation.util.ensureDirectoryExists
import com.skyd.fundation.util.joinPath
import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
val Const.DB_DIR: String
    get() = joinPath(
        Directories.applicationSupport,
        BuildKonfig.packageName,
        databaseDirectoryName(isDebug = Platform.isDebugBinary),
    ).ensureDirectoryExists()

expect val Const.DATA_STORE_DIR: String
