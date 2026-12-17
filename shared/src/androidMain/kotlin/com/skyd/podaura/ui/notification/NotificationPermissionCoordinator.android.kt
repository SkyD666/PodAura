package com.skyd.podaura.ui.notification

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class NotificationPermissionCoordinator(private val context: Context) {
    private var pendingRequest: CompletableDeferred<Boolean>? = null
    private var launcher: ActivityResultLauncher<String>? = null

    @get:MainThread
    val needsPermissionRequest: Boolean
        get() = pendingRequest == null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED

    suspend fun awaitPermission(): Boolean = withContext(Dispatchers.Main.immediate) {
        pendingRequest?.let { return@withContext it.await() }
        if (!needsPermissionRequest) {
            return@withContext NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
        val permissionLauncher = launcher ?: return@withContext false
        val result = CompletableDeferred<Boolean>()
        pendingRequest = result
        runCatching { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .onFailure { complete(false) }
        result.await()
    }

    private fun complete(granted: Boolean) {
        val result = pendingRequest ?: return
        pendingRequest = null
        result.complete(granted && NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    @Composable
    fun RegisterLauncher() {
        val permissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
            onResult = ::complete,
        )
        DisposableEffect(permissionLauncher) {
            launcher = permissionLauncher
            onDispose {
                launcher = null
                complete(false)
            }
        }
    }
}

internal val LocalNotificationPermissionCoordinator = staticCompositionLocalOf<NotificationPermissionCoordinator> {
    error("Missing notification permission coordinator")
}

@Composable
fun ProvideNotificationPermissionCoordinator(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val coordinator = remember(context) { NotificationPermissionCoordinator(context) }
    coordinator.RegisterLauncher()
    CompositionLocalProvider(LocalNotificationPermissionCoordinator provides coordinator, content = content)
}
