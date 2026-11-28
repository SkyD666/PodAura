package com.skyd.fundation.config

expect val usesSeparateDebugStorage: Boolean

fun buildScopedStorageName(name: String): String =
    if (usesSeparateDebugStorage) "$name-debug" else name

object Const {
    const val GITHUB_REPO = "https://github.com/SkyD666/PodAura"
    const val GITHUB_LATEST_RELEASE = "https://api.github.com/repos/SkyD666/PodAura/releases/latest"
    const val GITHUB_NEW_ISSUE_URL = "https://github.com/SkyD666/PodAura/issues/new"
    const val TELEGRAM_GROUP = "https://t.me/SkyD666Chat"
    const val DISCORD_SERVER = "https://discord.gg/pEWEjeJTa3"

    const val TRANSLATION_URL = "https://crowdin.com/project/podaura"

    const val AFADIAN_LINK = "https://afdian.com/a/SkyD666"
    const val BUY_ME_A_COFFEE_LINK = "https://www.buymeacoffee.com/SkyD666"

    const val RAYS_ANDROID_URL = "https://github.com/SkyD666/Rays-Android"
    const val RACA_ANDROID_URL = "https://github.com/SkyD666/Raca-Android"
    const val NIGHT_SCREEN_URL = "https://github.com/SkyD666/NightScreen"
}

expect val Const.FEED_ICON_DIR: String
expect val Const.MPV_CACHE_DIR: String
expect val Const.MPV_CONFIG_DIR: String
expect val Const.VIDEO_DIR: String
expect val Const.DEFAULT_FILE_PICKER_PATH: String
expect val Const.TEMP_PICTURES_DIR: String
expect val Const.MPV_FONT_DIR: String
expect val Const.PICTURES_DIR: String
