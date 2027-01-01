package com.skyd.podaura.model.preference

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.skyd.fundation.di.inject
import com.skyd.podaura.model.preference.appearance.AmoledDarkModePreference
import com.skyd.podaura.model.preference.appearance.DarkModePreference
import com.skyd.podaura.model.preference.appearance.DateStylePreference
import com.skyd.podaura.model.preference.appearance.ExpressiveColorPreference
import com.skyd.podaura.model.preference.appearance.NavigationBarLabelPreference
import com.skyd.podaura.model.preference.appearance.TextFieldStylePreference
import com.skyd.podaura.model.preference.appearance.ThemePreference
import com.skyd.podaura.model.preference.appearance.article.ArticleItemMinWidthPreference
import com.skyd.podaura.model.preference.appearance.article.ArticleItemTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.article.ArticleListTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.article.ArticleTopBarTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.article.ShowArticlePullRefreshPreference
import com.skyd.podaura.model.preference.appearance.article.ShowArticleTopBarRefreshPreference
import com.skyd.podaura.model.preference.appearance.feed.FeedDefaultGroupExpandPreference
import com.skyd.podaura.model.preference.appearance.feed.FeedItemGridTypeMinWidthPreference
import com.skyd.podaura.model.preference.appearance.feed.FeedListItemTypePreference
import com.skyd.podaura.model.preference.appearance.feed.FeedListTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.feed.FeedNumberBadgePreference
import com.skyd.podaura.model.preference.appearance.feed.FeedTopBarTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.media.MediaFileFilterPreference
import com.skyd.podaura.model.preference.appearance.media.MediaShowGroupTabPreference
import com.skyd.podaura.model.preference.appearance.media.MediaShowThumbnailPreference
import com.skyd.podaura.model.preference.appearance.media.item.MediaItemGridTypeCoverRatioPreference
import com.skyd.podaura.model.preference.appearance.media.item.MediaItemGridTypeMinWidthPreference
import com.skyd.podaura.model.preference.appearance.media.item.MediaItemListTypeMinWidthPreference
import com.skyd.podaura.model.preference.appearance.media.item.MediaListItemTypePreference
import com.skyd.podaura.model.preference.appearance.media.item.MediaSubListItemTypePreference
import com.skyd.podaura.model.preference.appearance.read.ReadContentTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.read.ReadLineHeightPreference
import com.skyd.podaura.model.preference.appearance.read.ReadTextSizePreference
import com.skyd.podaura.model.preference.appearance.read.ReadTopBarTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.search.SearchItemMinWidthPreference
import com.skyd.podaura.model.preference.appearance.search.SearchListTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.search.SearchTopBarTonalElevationPreference
import com.skyd.podaura.model.preference.behavior.DefaultHomeTabPreference
import com.skyd.podaura.model.preference.behavior.LoadNetImageOnWifiOnlyPreference
import com.skyd.podaura.model.preference.behavior.article.AlwaysShowArticleFilterPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleSwipeLeftActionPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleSwipeRightActionPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleTapActionPreference
import com.skyd.podaura.model.preference.behavior.article.DeduplicateTitleInDescPreference
import com.skyd.podaura.model.preference.behavior.calendar.CalendarHideMutedArticlePreference
import com.skyd.podaura.model.preference.behavior.feed.HideEmptyDefaultPreference
import com.skyd.podaura.model.preference.behavior.feed.HideMutedFeedPreference
import com.skyd.podaura.model.preference.behavior.media.MediaListSortAscPreference
import com.skyd.podaura.model.preference.behavior.media.MediaListSortByPreference
import com.skyd.podaura.model.preference.behavior.media.MediaSubListSortAscPreference
import com.skyd.podaura.model.preference.behavior.media.MediaSubListSortByPreference
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistMediaSortAscPreference
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistMediaSortByPreference
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistSortAscPreference
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistSortByPreference
import com.skyd.podaura.model.preference.behavior.playlist.ReverseLoadArticlePlaylistPreference
import com.skyd.podaura.model.preference.data.delete.KeepArticlesWithDownloadTasksPreference
import com.skyd.podaura.model.preference.data.delete.KeepFavoriteArticlesPreference
import com.skyd.podaura.model.preference.data.delete.KeepPlaylistArticlesPreference
import com.skyd.podaura.model.preference.data.delete.KeepUnreadArticlesPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleBeforePreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleFrequencyPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleKeepDownloadTasksPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleKeepFavoritePreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleKeepPlaylistPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleKeepUnreadPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleMaxCountPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleUseBeforePreference
import com.skyd.podaura.model.preference.data.delete.autodelete.AutoDeleteArticleUseMaxCountPreference
import com.skyd.podaura.model.preference.data.delete.autodelete.UseAutoDeletePreference
import com.skyd.podaura.model.preference.data.medialib.MediaLibLocationPreference
import com.skyd.podaura.model.preference.language.AppLanguagePreference
import com.skyd.podaura.model.preference.player.BackgroundPlayPreference
import com.skyd.podaura.model.preference.player.DirectBackgroundPlayPreference
import com.skyd.podaura.model.preference.player.HardwareDecodePreference
import com.skyd.podaura.model.preference.player.MpvCacheDirPreference
import com.skyd.podaura.model.preference.player.MpvConfigDirPreference
import com.skyd.podaura.model.preference.player.PauseOnScreenOffPreference
import com.skyd.podaura.model.preference.player.PlayerAutoPipPreference
import com.skyd.podaura.model.preference.player.PlayerDoubleTapPreference
import com.skyd.podaura.model.preference.player.PlayerForwardSecondsPreference
import com.skyd.podaura.model.preference.player.PlayerLoopModePreference
import com.skyd.podaura.model.preference.player.PlayerMaxBackCacheSizePreference
import com.skyd.podaura.model.preference.player.PlayerMaxCacheSizePreference
import com.skyd.podaura.model.preference.player.PlayerReplaySecondsPreference
import com.skyd.podaura.model.preference.player.PlayerSeekOptionPreference
import com.skyd.podaura.model.preference.player.PlayerShowForwardSecondsButtonPreference
import com.skyd.podaura.model.preference.player.PlayerShowProgressIndicatorPreference
import com.skyd.podaura.model.preference.player.PlayerShowReplaySecondsButtonPreference
import com.skyd.podaura.model.preference.player.PlayerShowScreenshotButtonPreference
import com.skyd.podaura.model.preference.rss.ParseLinkTagAsEnclosurePreference
import com.skyd.podaura.model.preference.rss.RssSyncBatteryNotLowConstraintPreference
import com.skyd.podaura.model.preference.rss.RssSyncChargingConstraintPreference
import com.skyd.podaura.model.preference.rss.RssSyncFrequencyPreference
import com.skyd.podaura.model.preference.rss.RssSyncWifiConstraintPreference
import com.skyd.podaura.model.preference.search.IntersectSearchBySpacePreference
import com.skyd.podaura.model.preference.search.UseRegexSearchPreference
import okio.Path.Companion.toPath

fun createDataStore(dirPath: () -> String): DataStore<Preferences> =
    PreferenceDataStoreFactory.createWithPath(
        produceFile = { dirPath().toPath().resolve(dataStoreFileName) }
    )

internal const val dataStoreFileName = "App.preferences_pb"

val dataStore: DataStore<Preferences> by inject()

/**
 * Preferences provided through SettingsProvider and included in settings import/export.
 * AcceptTermsPreference is intentionally excluded.
 */
val preferences: List<BasePreference<*>> by lazy {
    listOf(
        // General
        IgnoreUpdateVersionPreference,

        // Appearance
        AmoledDarkModePreference,
        DarkModePreference,
        DateStylePreference,
        ExpressiveColorPreference,
        NavigationBarLabelPreference,
        TextFieldStylePreference,
        ThemePreference,
        ArticleItemMinWidthPreference,
        ArticleItemTonalElevationPreference,
        ArticleListTonalElevationPreference,
        ArticleTopBarTonalElevationPreference,
        ShowArticlePullRefreshPreference,
        ShowArticleTopBarRefreshPreference,
        FeedDefaultGroupExpandPreference,
        FeedItemGridTypeMinWidthPreference,
        FeedListItemTypePreference,
        FeedListTonalElevationPreference,
        FeedNumberBadgePreference,
        FeedTopBarTonalElevationPreference,
        MediaFileFilterPreference,
        MediaShowGroupTabPreference,
        MediaShowThumbnailPreference,
        MediaItemGridTypeCoverRatioPreference,
        MediaItemGridTypeMinWidthPreference,
        MediaItemListTypeMinWidthPreference,
        MediaListItemTypePreference,
        MediaSubListItemTypePreference,
        ReadContentTonalElevationPreference,
        ReadLineHeightPreference,
        ReadTextSizePreference,
        ReadTopBarTonalElevationPreference,
        SearchItemMinWidthPreference,
        SearchListTonalElevationPreference,
        SearchTopBarTonalElevationPreference,

        // Behavior
        DefaultHomeTabPreference,
        LoadNetImageOnWifiOnlyPreference,
        AlwaysShowArticleFilterPreference,
        ArticleSwipeLeftActionPreference,
        ArticleSwipeRightActionPreference,
        ArticleTapActionPreference,
        DeduplicateTitleInDescPreference,
        CalendarHideMutedArticlePreference,
        HideEmptyDefaultPreference,
        HideMutedFeedPreference,
        MediaListSortAscPreference,
        MediaListSortByPreference,
        MediaSubListSortAscPreference,
        MediaSubListSortByPreference,
        PlaylistMediaSortAscPreference,
        PlaylistMediaSortByPreference,
        PlaylistSortAscPreference,
        PlaylistSortByPreference,
        ReverseLoadArticlePlaylistPreference,

        // Data
        KeepArticlesWithDownloadTasksPreference,
        KeepFavoriteArticlesPreference,
        KeepPlaylistArticlesPreference,
        KeepUnreadArticlesPreference,
        AutoDeleteArticleBeforePreference,
        AutoDeleteArticleFrequencyPreference,
        AutoDeleteArticleKeepDownloadTasksPreference,
        AutoDeleteArticleKeepFavoritePreference,
        AutoDeleteArticleKeepPlaylistPreference,
        AutoDeleteArticleKeepUnreadPreference,
        AutoDeleteArticleMaxCountPreference,
        AutoDeleteArticleUseBeforePreference,
        AutoDeleteArticleUseMaxCountPreference,
        UseAutoDeletePreference,
        MediaLibLocationPreference,

        // Language
        AppLanguagePreference,

        // Player
        BackgroundPlayPreference,
        DirectBackgroundPlayPreference,
        HardwareDecodePreference,
        MpvCacheDirPreference,
        MpvConfigDirPreference,
        PauseOnScreenOffPreference,
        PlayerAutoPipPreference,
        PlayerDoubleTapPreference,
        PlayerForwardSecondsPreference,
        PlayerLoopModePreference,
        PlayerMaxBackCacheSizePreference,
        PlayerMaxCacheSizePreference,
        PlayerReplaySecondsPreference,
        PlayerSeekOptionPreference,
        PlayerShowForwardSecondsButtonPreference,
        PlayerShowProgressIndicatorPreference,
        PlayerShowReplaySecondsButtonPreference,
        PlayerShowScreenshotButtonPreference,

        // RSS
        ParseLinkTagAsEnclosurePreference,
        RssSyncBatteryNotLowConstraintPreference,
        RssSyncChargingConstraintPreference,
        RssSyncFrequencyPreference,
        RssSyncWifiConstraintPreference,

        // Search
        IntersectSearchBySpacePreference,
        UseRegexSearchPreference,
    )
}
