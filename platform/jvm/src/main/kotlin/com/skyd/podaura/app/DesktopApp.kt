package com.skyd.podaura.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.skyd.compone.local.WindowController
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.DesktopSession
import com.skyd.podaura.model.preference.language.initializePlatformAppLanguage
import com.skyd.podaura.ui.notification.DesktopArticleNotifications
import com.skyd.podaura.ui.window.CrashWindow
import com.skyd.podaura.ui.window.DesktopOpenFiles
import com.skyd.podaura.ui.window.DesktopWindowHost
import com.skyd.podaura.ui.window.DesktopWindowId
import com.skyd.podaura.ui.window.initWindowsAppIdentity
import com.skyd.podaura.ui.window.rememberDesktopAppState
import com.skyd.podaura.util.CrashHandler
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean

internal fun runDesktopApp(args: Array<String>, openSession: suspend () -> DesktopSession) {
    val openFiles = DesktopOpenFiles()
    // A second Windows launch only forwards its files to the running instance.
    val session = try {
        if (platform == Platform.Windows && !openFiles.start(args)) {
            openFiles.close()
            return
        }
        runBlocking { openSession() }
    } catch (error: Throwable) {
        openFiles.close()
        throw error
    }
    val closed = AtomicBoolean()
    val cleanup = {
        if (closed.compareAndSet(false, true)) {
            openFiles.use {
                runBlocking { session.shutdown() }
            }
        }
    }
    val shutdownHook = Thread(cleanup, "PodAura application cleanup")
    Runtime.getRuntime().addShutdownHook(shutdownHook)
    try {
        if (platform == Platform.macOS_Jvm) {
            runBlocking { initializePlatformAppLanguage() }
            // AWT reads this at startup; rootPane client properties do not affect native dialogs.
            System.setProperty("apple.awt.application.appearance", "system")
            DesktopArticleNotifications.initialize()
        }
        if (platform != Platform.Windows && !openFiles.start(args)) return
        runDesktopApplication(openFiles = openFiles, session = session)
    } finally {
        cleanup()
        Runtime.getRuntime().removeShutdownHook(shutdownHook)
    }
}

private fun runDesktopApplication(openFiles: DesktopOpenFiles, session: DesktopSession) {
    initWindowsAppIdentity()
    DesktopArticleNotifications.initialize()

    var crashMessage by mutableStateOf("")
    CrashHandler.init(onCrash = { crashMessage = it })

    // https://www.jetbrains.com/help/kotlin-multiplatform-dev/compose-desktop-swing-interoperability.html#experimental-interop-blending
    System.setProperty("compose.interop.blending", "true")

    session.start()

    application {
        if (crashMessage.isBlank()) {
            val appState = rememberDesktopAppState()
            LaunchedEffect(appState) {
                DesktopArticleNotifications.activations.collect { uri ->
                    val deeplink = DesktopArticleNotifications.articleDeeplink(uri)
                    if (deeplink != null) appState.openMainPage(deeplink)
                    else appState.windowManager.activate(DesktopWindowId.Main)
                }
            }
            LaunchedEffect(appState) {
                openFiles.requests.collect { files ->
                    if (files.isEmpty()) {
                        appState.windowManager.activate(DesktopWindowId.Main)
                    } else {
                        appState.openFiles(files)
                    }
                }
            }
            val exitScope = rememberCoroutineScope()
            var exiting by remember { mutableStateOf(false) }
            val exitPodAura: () -> Unit = {
                if (!exiting) {
                    exiting = true
                    exitScope.launch {
                        appState.shutdown()
                        exitApplication()
                    }
                }
            }
            val windowController = remember(appState) {
                WindowController(onClose = exitPodAura)
            }
            val mainWindowState = rememberWindowState(
                position = WindowPosition.Aligned(alignment = Alignment.Center),
                size = DpSize(1200.dp, 800.dp),
            )

            appState.windowManager.windows.forEach { entry ->
                key(entry.id) {
                    DesktopWindowHost(
                        entry = entry,
                        appState = appState,
                        mainWindowState = mainWindowState,
                        mainWindowController = windowController,
                    )
                }
            }
        } else {
            CrashWindow(
                onCloseRequest = ::exitApplication,
                crashInfo = crashMessage,
            )
        }
    }
}
