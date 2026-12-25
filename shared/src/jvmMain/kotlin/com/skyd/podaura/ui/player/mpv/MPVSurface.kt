@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.skyd.podaura.ui.player.mpv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import co.touchlab.kermit.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.openani.mediamp.mpv.internal.MpvSurfaceDrawResolver
import org.openani.mediamp.mpv.internal.supportsSurfaceBackend
import org.openani.mediamp.mpv.utils.SkiaLayerRedrawer
import org.openani.mediamp.mpv.utils.SkiaRenderDeviceInterop
import org.openani.mediamp.mpv.utils.findSkiaLayer
import kotlin.time.Duration.Companion.milliseconds

/**
 * The mediamp surface implementation adapted to the raw [MPV] handle. Keeping the raw handle is
 * important: mediamp's high-level player initializes mpv in its constructor, before PodAura can
 * apply config-dir and the user's initialization options.
 */
@Composable
internal fun MPVSurface(
    player: MPV,
    modifier: Modifier,
) {
    if (!supportsSurfaceBackend()) {
        Box(modifier)
        return
    }
    val logger = remember { Logger.withTag("MPVSurface") }
    val window = LocalAwtWindow.current
    val layerRedrawer = remember(window) {
        if (window == null) {
            logger.e { "LocalAwtWindow.current is null; cannot locate SkiaLayer" }
            return@remember null
        }
        val layer = window.findSkiaLayer()
        if (layer == null) {
            logger.e { "No SkiaLayer found in player window" }
            return@remember null
        }
        SkiaLayerRedrawer(layer)
    }
    var interop by remember(player, layerRedrawer) { mutableStateOf<SkiaRenderDeviceInterop?>(null) }
    var interopSettled by remember(player, layerRedrawer) { mutableStateOf(layerRedrawer == null) }
    LaunchedEffect(player, layerRedrawer) {
        val liveLayer = layerRedrawer ?: return@LaunchedEffect
        liveLayer.rendererChanges.collectLatest {
            while (liveLayer.redrawerOrNull == null) delay(50.milliseconds)
            val previousBackend = player.currentBackendToken
            val selected: SkiaRenderDeviceInterop? = try {
                val value = player.createSkiaInterop(liveLayer)
                if (value != null && value !is SkiaRenderDeviceInterop) {
                    error("Unsupported Skia interop: ${value.javaClass}")
                }
                value as? SkiaRenderDeviceInterop
            } catch (throwable: Throwable) {
                logger.e(throwable) { "Skia device interop initialization failed" }
                null
            }
            if (selected == null || interop == null || player.currentBackendToken !== previousBackend) {
                interop = selected
            }
            interopSettled = true
        }
    }
    val activeInterop = interop
    val drawResolver: MpvSurfaceDrawResolver? = remember(player, activeInterop) {
        activeInterop?.let { player.renderContextLifecycle?.createDrawResolver(it) }
    }
    val frameTick = remember(player) { mutableLongStateOf(0L) }
    val canvasSize = remember(player) { mutableStateOf(IntSize.Zero) }
    var renderContextReady by remember(player) { mutableStateOf(false) }
    val loggedStates = remember(player) { mutableSetOf<String>() }
    fun logOnce(state: String, isError: Boolean = false) {
        if (loggedStates.add(state)) {
            if (isError) {
                logger.e { state }
            } else {
                logger.d { state }
            }
        }
    }

    DisposableEffect(player, activeInterop) {
        if (activeInterop != null) player.acquireSurface()
        renderContextReady = activeInterop != null && player.renderContextLifecycle?.createEagerly() == true
        if (activeInterop != null && !renderContextReady &&
            player.renderContextLifecycle?.deferredReadiness != true
        ) {
            logger.e { "Failed to create eager mpv render context" }
        }
        if (renderContextReady) {
            player.setRenderUpdateListener { frameTick.longValue++ }
        }
        onDispose {
            player.setRenderUpdateListener(null)
            if (activeInterop != null) player.releaseSurface()
            renderContextReady = false
        }
    }

    LaunchedEffect(player, activeInterop) {
        val deviceInterop = activeInterop ?: return@LaunchedEffect
        val deferredReadiness = player.renderContextLifecycle?.deferredReadiness == true
        var configured = false
        snapshotFlow { canvasSize.value }
            .filter { it.width > 0 && it.height > 0 }
            .collectLatest { size ->
                if (deferredReadiness) {
                    snapshotFlow { renderContextReady }.first { it }
                }
                if (configured) delay(150.milliseconds)
                while (true) {
                    if (player.isClosed) return@collectLatest
                    val devicePtr = runCatching { deviceInterop.renderDevicePtr }.getOrNull()
                    if (devicePtr != null &&
                        player.requestSurface(size.width, size.height, devicePtr)
                    ) {
                        configured = true
                        break
                    }
                    if (deferredReadiness) break
                    delay(50.milliseconds)
                }
            }
    }

    Canvas(modifier.onSizeChanged { canvasSize.value = it }) {
        frameTick.longValue
        if (player.isClosed) return@Canvas
        val resolver = drawResolver
        if (resolver == null) {
            if (interopSettled) {
                logOnce("Skia interop unavailable; video stays black", isError = true)
            } else {
                logOnce("Skia interop not initialized yet")
            }
            return@Canvas
        }
        if (layerRedrawer != null && !player.rendersFor(layerRedrawer)) {
            logOnce("Skiko switched its renderer; waiting for mpv render path to follow")
            return@Canvas
        }
        val drawPass = resolver.resolveDrawPass(renderContextReady)
        if (drawPass != null && !renderContextReady) {
            // On Linux this is the first draw for which the GLX environment is attached.
            // The lifecycle invokes MPV's readiness callback while resolving this pass, which
            // flushes all queued loadfile/playlist commands.
            player.setRenderUpdateListener { frameTick.longValue++ }
            renderContextReady = true
        }
        if (drawPass == null) {
            logOnce("Render context is not ready")
            return@Canvas
        }
        // Null before Skia's first GPU frame, and always on Skiko's software redrawers:
        // GPU ring consumers wait for it, while CPU readback consumers draw without it.
        val directContext = drawPass.directContext
        val width = size.width.toInt()
        val height = size.height.toInt()
        if (width <= 0 || height <= 0) return@Canvas
        drawPass.renderDevicePtr.invoke()?.let {
            player.refreshDeviceIfChanged(it)
        }

        val frame = player.currentFrameImage(directContext)
        if (frame == null) {
            if (directContext == null) {
                logOnce("Skia DirectContext is not initialized yet")
            } else {
                logOnce("Surface ring has no rendered frame")
            }
        } else {
            logOnce("Rendering video through ${player.rendererName ?: resolver.rendererName}")
            val scale = minOf(
                size.width / frame.width.toFloat(),
                size.height / frame.height.toFloat(),
            )
            val dstWidth = frame.width * scale
            val dstHeight = frame.height * scale
            val dx = (size.width - dstWidth) / 2f
            val dy = (size.height - dstHeight) / 2f
            drawIntoCanvas { canvas ->
                canvas.skiaCanvas.drawImageRect(
                    image = frame,
                    src = Rect.makeWH(frame.width.toFloat(), frame.height.toFloat()),
                    dst = Rect.makeXYWH(dx, dy, dstWidth, dstHeight),
                    samplingMode = SamplingMode.LINEAR,
                    paint = null,
                    strict = true,
                )
            }
        }
    }
}
