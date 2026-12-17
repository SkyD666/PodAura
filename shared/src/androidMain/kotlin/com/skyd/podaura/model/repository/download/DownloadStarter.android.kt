package com.skyd.podaura.model.repository.download

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.podaura.model.download.ArticleDownloadSource
import com.skyd.podaura.model.preference.dataStore
import com.skyd.podaura.ui.notification.LocalNotificationPermissionCoordinator
import com.skyd.podaura.ui.notification.NotificationPermissionCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AndroidDownloadStarter private constructor(
    private val context: Context,
    private val permissionCoordinator: NotificationPermissionCoordinator? = null,
    private val onNotificationPermissionDenied: () -> Unit = {},
) : DownloadStarter() {
    constructor(context: Context) : this(
        context = context,
        permissionCoordinator = null,
    )

    override suspend fun download(
        url: String,
        type: String?,
        articleDownloadSource: ArticleDownloadSource?,
        automatic: Boolean,
        constraints: DownloadConstraints,
    ): Boolean {
        val showSilentDownloadNotice = !automatic && shouldShowSilentDownloadNotice()
        val queued = super.download(
            url = url,
            type = type,
            articleDownloadSource = articleDownloadSource,
            automatic = automatic,
            constraints = constraints,
        )
        if (showSilentDownloadNotice) {
            withContext(Dispatchers.Main.immediate) { onNotificationPermissionDenied() }
        }
        return queued
    }

    private suspend fun shouldShowSilentDownloadNotice(): Boolean {
        val coordinator = permissionCoordinator ?: return false
        return try {
            val allowed = awaitDownloadPermission(coordinator) && downloadChannelEnabled()
            !allowed && claimOnce(SILENT_NOTICE_SHOWN_KEY)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A notification failure must not block the download.
            false
        }
    }

    private suspend fun awaitDownloadPermission(
        coordinator: NotificationPermissionCoordinator,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        permissionMutex.withLock {
            if (coordinator.needsPermissionRequest) {
                val firstPrompt = claimOnce(PERMISSION_REQUESTED_KEY)
                // Another caller may have started a request while DataStore was suspended.
                if (!firstPrompt && coordinator.needsPermissionRequest) return@withLock false
            }
            coordinator.awaitPermission()
        }
    }

    private fun downloadChannelEnabled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(DOWNLOAD_NOTIFICATION_CHANNEL_ID)
        return channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private suspend fun claimOnce(key: Preferences.Key<Boolean>): Boolean {
        var claimed = false
        dataStore.edit { preferences ->
            if (preferences[key] != true) {
                preferences[key] = true
                claimed = true
            }
        }
        return claimed
    }

    override fun openNotificationSettings() {
        val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val notificationSettingsIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            null
        }
        if (notificationSettingsIntent == null ||
            runCatching { context.startActivity(notificationSettingsIntent) }.isFailure
        ) {
            val _ = runCatching { context.startActivity(appDetailsIntent) }
        }
    }

    companion object {
        private val permissionMutex = Mutex()
        private val PERMISSION_REQUESTED_KEY = booleanPreferencesKey(
            "downloadNotificationPermissionRequested"
        )
        private val SILENT_NOTICE_SHOWN_KEY = booleanPreferencesKey(
            "downloadSilentNotificationNoticeShown"
        )
        private const val DOWNLOAD_NOTIFICATION_CHANNEL_ID = "downloadChannel"

        internal fun withPermissionCoordinator(
            context: Context,
            permissionCoordinator: NotificationPermissionCoordinator,
            onNotificationPermissionDenied: () -> Unit,
        ) = AndroidDownloadStarter(
            context = context,
            permissionCoordinator = permissionCoordinator,
            onNotificationPermissionDenied = onNotificationPermissionDenied,
        )
    }
}

@Composable
actual fun rememberDownloadStarter(
    onNotificationPermissionDenied: () -> Unit,
): DownloadStarter {
    val context = LocalContext.current
    val latestDeniedCallback by rememberUpdatedState(onNotificationPermissionDenied)
    val coordinator = LocalNotificationPermissionCoordinator.current
    return remember(context, coordinator) {
        AndroidDownloadStarter.withPermissionCoordinator(
            context = context.applicationContext,
            permissionCoordinator = coordinator,
            onNotificationPermissionDenied = { latestDeniedCallback() },
        )
    }
}
