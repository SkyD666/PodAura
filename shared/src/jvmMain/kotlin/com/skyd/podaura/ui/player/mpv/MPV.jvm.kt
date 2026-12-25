@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.skyd.podaura.ui.player.mpv

import co.touchlab.kermit.Logger
import coil3.Bitmap
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.ui.PlatformSurfaceHolder
import com.skyd.podaura.util.media.runtime.prepareMpvRuntime
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.RenderUpdateListener
import org.openani.mediamp.mpv.internal.MpvBackendChange
import org.openani.mediamp.mpv.internal.MpvBackendSelection
import org.openani.mediamp.mpv.internal.MpvRenderContextHost
import org.openani.mediamp.mpv.internal.MpvRenderContextLifecycle
import org.openani.mediamp.mpv.internal.MpvSurfaceBackend
import org.openani.mediamp.mpv.internal.MpvSurfaceConsumer
import org.openani.mediamp.mpv.internal.OpenGLSurfaceRingBackend
import org.openani.mediamp.mpv.internal.currentSurfaceBackend
import org.openani.mediamp.mpv.internal.runOnAwtEventThreadAndWait
import org.openani.mediamp.mpv.utils.SkiaGpuAccess
import org.openani.mediamp.mpv.utils.SkiaLayerRedrawer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import org.openani.mediamp.mpv.EventListener as MediampEventListener

actual class MPV {
    private val logger = Logger.withTag("MPV")

    // MPVHandle's constructor only creates mpv. Unlike MpvMediampPlayer's constructor it
    // deliberately does not call mpv_initialize(), allowing common configuration to be applied
    // first.
    private val mpvHandle = run {
        // The engine creates MPV on its IO dispatcher, so extraction and upgrades never
        // block opening the player window and failures use the engine's retry flow.
        prepareMpvRuntime()
        MPVHandle(Any())
    }

    private class Rendering(
        val backend: MpvSurfaceBackend,
        val surface: MpvSurfaceConsumer,
        val lifecycle: MpvRenderContextLifecycle,
    )

    @Volatile
    private var rendering: Rendering? = null
    private val backendSelection = MpvBackendSelection()
    private var gpuAccess: SkiaGpuAccess? = null
    private val pendingCommandsLock = Any()
    private val pendingCommands = mutableListOf<Array<out String>>()
    private var flushingCommands = false

    actual val hasPendingCommands: Boolean
        get() = synchronized(pendingCommandsLock) { flushingCommands || pendingCommands.isNotEmpty() }
    private var activeSurfaces = 0
    private var backgroundVideoOutput = false
    private val closed = AtomicBoolean(false)
    private val playbackSessionActive = AtomicBoolean(false)

    private val surfaceRing: MpvSurfaceConsumer? get() = rendering?.surface

    internal val isClosed: Boolean get() = closed.get()
    internal val currentBackendToken: Any? get() = rendering?.backend
    internal val rendererName: String? get() = surfaceRing?.rendererName
    internal val renderContextLifecycle: MpvRenderContextLifecycle? get() = rendering?.lifecycle

    private fun <T> withGpuAccess(action: () -> T): T {
        val access = gpuAccess
        return if (access == null) action() else access.withLock(action)
    }

    private fun bindGpuAccess(renderer: Any) {
        if (gpuAccess?.renderer === renderer) return
        val next = SkiaGpuAccess(renderer)
        // Drop the previous context's resources under its own lock before switching.
        gpuAccess?.withLock { surfaceRing?.invalidateForRenderEnvironmentChange() }
        gpuAccess = next
    }

    private fun attachBackend(backend: MpvSurfaceBackend) = synchronized(pendingCommandsLock) {
        if (closed.get()) return@synchronized
        rendering?.let {
            check(it.backend === backend) {
                "Attaching ${backend.rendererName} over ${it.backend.rendererName}; detach the current backend first"
            }
            return@synchronized
        }
        val surface = backend.createSurfaceConsumer(mpvHandle.ptr)
        val lifecycle = backend.createRenderContextLifecycle(
            object : MpvRenderContextHost {
                override val handle: MPVHandle get() = mpvHandle
                override fun hasActivePlaybackSession(): Boolean = playbackSessionActive.get()
                override fun onRenderContextReady() {
                    restoreVideoOutput()
                    flushPendingCommands()
                }

                override fun invalidateSurfaceRingForEnvironmentChange() {
                    withGpuAccess { surface.invalidateForRenderEnvironmentChange() }
                }
            },
        )
        lifecycle.initialize()
        rendering = Rendering(backend, surface, lifecycle)
        if (lifecycle.ensureReadyForLoad()) {
            restoreVideoOutput()
            flushPendingCommands()
        }
    }

    private fun detachBackend() {
        val current = synchronized(pendingCommandsLock) {
            rendering.also { rendering = null }
        } ?: return
        withGpuAccess { current.surface.release() }
        current.lifecycle.detach()
        current.backend.destroyRenderContext(mpvHandle.ptr)
    }

    // mediamp only supports a single EventListener, so one fan-out listener is registered and it
    // forwards to this set. CopyOnWriteArraySet because mpv dispatches on its own thread while
    // the UI thread adds/removes listeners.
    private val eventListeners = CopyOnWriteArraySet<EventListener>()

    private val fanOutEventListener = object : MediampEventListener {
        override fun onPropertyChange(name: String) =
            eventListeners.forEach { it.onPropertyChange(name) }

        override fun onPropertyChange(name: String, value: Boolean) =
            eventListeners.forEach { it.onPropertyChange(name, value) }

        override fun onPropertyChange(name: String, value: Long) =
            eventListeners.forEach { it.onPropertyChange(name, value) }

        override fun onPropertyChange(name: String, value: Double) =
            eventListeners.forEach { it.onPropertyChange(name, value) }

        override fun onPropertyChange(name: String, value: String) =
            eventListeners.forEach { it.onPropertyChange(name, value) }

        override fun onStartFile(playlistEntryId: Long) {
        }

        override fun onEndFile(reason: Int, mpvError: Int, playlistEntryId: Long) {
            eventListeners.forEach { it.onEndFile(reason, mpvError, playlistEntryId) }
        }

        override fun onEvent(event: Int) {
            // mediamp sends both callbacks for END_FILE. The rich callback above is the canonical
            // one so saving playback position and state reduction happen exactly once.
            if (event != MPVEvent.END_FILE) eventListeners.forEach { it.onEvent(event) }
        }
    }

    actual fun initialize() {
        option("vo", "libmpv")
        option("gpu-dumb-mode", "no")
        option("target-prim", "bt.709")
        option("target-trc", "srgb")
        option("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        option("volume-max", "200")
        option("vd-lavc-film-grain", "cpu")

        when (platform) {
            Platform.macOS_Jvm -> {
                option("ao", "coreaudio")
            }

            Platform.Windows -> {
                option("ao", "wasapi")
                option("audio-client-name", "PodAura")
            }

            Platform.Linux -> {
                option("ao", "pulse,alsa")
            }

            else -> {}
        }
        // Match mediamp's initialization sequence: install its event bridge before
        // mpv_initialize(), then apply the post-init lifecycle options before creating the
        // platform render context. Creating the render context first and changing VO lifecycle
        // options afterwards leaves the macOS surface alive but without renderable frames.
        mpvHandle.setEventListener(fanOutEventListener)
        check(mpvHandle.initialize()) { "Failed to initialize mpv" }
        if (platform == Platform.Windows) {
            // ISimpleAudioVolume controls shared sessions. Apply after user config is loaded.
            option("ao", "wasapi")
            option("audio-exclusive", "no")
            option("audio-spdif", "")
            // The volume backend prepares and pins each endpoint before routing audio to it.
            option("audio-fallback-to-null", "yes")
        }
        option("save-position-on-quit", "no")
        option("force-window", "no")
        option("idle", "yes")
        option("keep-open", "always")
        // Windows selects its backend only after the window has a live Skiko redrawer.
        currentSurfaceBackend()?.let { attachBackend(it) }
    }

    actual fun destroy() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(pendingCommandsLock) {
            pendingCommands.clear()
        }
        playbackSessionActive.set(false)
        val current = rendering
        // The surface ring keeps the raw handle pointer, so release it under the renderer's
        // GPU lock on the EDT before finalizing the handle. Its composable may dispose one
        // snapshot later and will see closed == true.
        runCatching {
            runOnAwtEventThreadAndWait {
                withGpuAccess { current?.surface?.release() }
                if (current?.backend === OpenGLSurfaceRingBackend) {
                    current.backend.destroyRenderContext(mpvHandle.ptr)
                }
            }
        }.onFailure {
            withGpuAccess { current?.surface?.release() }
        }
        mpvHandle.destroy()
        // destroy() terminates mpv; close() releases the native wrapper itself.
        mpvHandle.close()
        eventListeners.clear()
    }

    actual fun attachSurface(surfaceHolder: PlatformSurfaceHolder) {
        org.openani.mediamp.mpv.attachSurface(mpvHandle.ptr, Any())
    }

    actual fun detachSurface() {
        org.openani.mediamp.mpv.detachSurface(mpvHandle.ptr)
    }

    actual fun addEventListener(listener: EventListener) {
        eventListeners += listener
    }

    actual fun removeEventListener(listener: EventListener) {
        eventListeners -= listener
    }

    actual fun command(vararg command: String) {
        if (closed.get()) return
        synchronized(pendingCommandsLock) {
            if (flushingCommands || pendingCommands.isNotEmpty()) {
                pendingCommands += command
                return
            }
            val commandName = command.firstOrNull()
            // Pure append edits the queue without starting a file. It must remain synchronous
            // while a newly opened window is still preparing its render context.
            if ((commandName == "loadfile" || commandName == "loadlist") &&
                command.getOrNull(2) != "append"
            ) {
                if (activeSurfaces == 0) {
                    // No player window: start audio immediately, including video files.
                    mpvHandle.setPropertyString("vo", "null")
                    backgroundVideoOutput = true
                } else if (renderContextLifecycle?.ensureReadyForLoad() != true) {
                    pendingCommands += command
                    return
                }
            }
        }
        updatePlaybackSession(command)
        mpvHandle.command(*command)
    }

    private fun flushPendingCommands() {
        synchronized(pendingCommandsLock) {
            if (flushingCommands || pendingCommands.isEmpty()) return
            flushingCommands = true
        }
        var drained = false
        try {
            while (!closed.get()) {
                val commands = synchronized(pendingCommandsLock) {
                    if (pendingCommands.isEmpty()) {
                        flushingCommands = false
                        drained = true
                        return
                    }
                    pendingCommands.toList().also { pendingCommands.clear() }
                }
                commands.forEach {
                    updatePlaybackSession(it)
                    mpvHandle.command(*it)
                }
            }
        } finally {
            if (!drained) synchronized(pendingCommandsLock) { flushingCommands = false }
        }
    }

    private fun updatePlaybackSession(command: Array<out String>) {
        when (command.firstOrNull()) {
            "loadfile", "loadlist" -> if (command.getOrNull(2) != "append") playbackSessionActive.set(true)
            "stop" -> playbackSessionActive.set(false)
        }
    }

    actual fun option(key: String, value: String) {
        mpvHandle.option(key, value)
    }

    actual fun getPropertyInt(name: String): Int = mpvHandle.getPropertyInt(name)
    actual fun getPropertyBoolean(name: String): Boolean = mpvHandle.getPropertyBoolean(name)
    actual fun getPropertyDouble(name: String): Double = mpvHandle.getPropertyDouble(name)
    actual fun getPropertyString(name: String): String? = mpvHandle.getPropertyString(name)
    actual fun setPropertyInt(name: String, value: Int) {
        mpvHandle.setPropertyInt(name, value)
    }

    actual fun setPropertyBoolean(name: String, value: Boolean) {
        mpvHandle.setPropertyBoolean(name, value)
    }

    actual fun setPropertyDouble(name: String, value: Double) {
        mpvHandle.setPropertyDouble(name, value)
    }

    actual fun setPropertyString(name: String, value: String) {
        mpvHandle.setPropertyString(name, value)
    }

    actual fun observeProperty(name: String, format: MPVFormat) {
        mpvHandle.observeProperty(name, format.toMediampFormat())
    }

    // Match by name first: a mediamp update that reorders or inserts an entry would make the plain
    // `entries[ordinal]` lookup silently observe the wrong format, or throw IndexOutOfBounds.
    private fun MPVFormat.toMediampFormat(): org.openani.mediamp.mpv.MPVFormat {
        val entries = org.openani.mediamp.mpv.MPVFormat.entries
        return entries.firstOrNull { it.name == name }
            ?: entries.getOrNull(ordinal)
            ?: entries.first()
    }

    actual fun grabThumbnail(dimension: Int): Bitmap? = null

    internal fun rendersFor(layerRedrawer: SkiaLayerRedrawer): Boolean {
        val current = rendering?.backend ?: return false
        val preferred = currentSurfaceBackend(layerRedrawer) ?: return false
        if (current !== backendSelection.resolve(preferred)) return false
        val redrawer = layerRedrawer.redrawerOrNull ?: return false
        return gpuAccess?.renderer === redrawer
    }

    // Do not expose mediamp's internal SkiaRenderDeviceInterop as this method's return type.
    // With INVISIBLE_REFERENCE suppression Kotlin 2.4+ otherwise emits a bogus checkcast Void at
    // the call site, which turns every valid SkiaMetalInterop into ClassCastException.
    internal fun createSkiaInterop(layerRedrawer: SkiaLayerRedrawer): Any? {
        if (closed.get()) return null
        val preferred = currentSurfaceBackend(layerRedrawer) ?: return null
        val backend = backendSelection.resolve(preferred)
        val current = rendering?.backend
        when (MpvBackendSelection.change(current, backend, playbackSessionActive.get())) {
            MpvBackendChange.KEEP -> {}
            MpvBackendChange.REPLACE -> {
                logger.i {
                    "Switching mpv render path from ${current?.rendererName} to ${backend.rendererName}"
                }
                detachBackend()
            }

            MpvBackendChange.REFUSE_DURING_PLAYBACK -> {
                logger.e {
                    "Skiko switched its renderer during playback; ${current?.rendererName} render path " +
                        "cannot follow to ${backend.rendererName} without reopening media, video stays black"
                }
                return null
            }
        }
        if (MpvBackendSelection.fallbackWhenUnavailable(backend) != null &&
            !backend.createRenderContext(mpvHandle.ptr)
        ) {
            backendSelection.markUnavailable(backend)?.let { fallback ->
                logger.w {
                    "${backend.rendererName} render context unavailable; using ${fallback.rendererName} instead"
                }
                return createSkiaInterop(layerRedrawer)
            }
        }
        bindGpuAccess(layerRedrawer.redrawer)
        val interop = backend.createSkiaInterop(layerRedrawer)
        if (rendering == null) {
            runCatching { interop.renderDevicePtr }.getOrNull()
                ?.let { backend.hintConsumerDevice(mpvHandle.ptr, it) }
        }
        attachBackend(backend)
        return interop
    }

    internal fun requestSurface(width: Int, height: Int, devicePtr: Long): Boolean = withGpuAccess {
        !closed.get() && (surfaceRing?.requestSurface(width, height, devicePtr) ?: false)
    }

    internal fun refreshDeviceIfChanged(devicePtr: Long): Unit = withGpuAccess {
        if (!closed.get()) surfaceRing?.refreshDeviceIfChanged(devicePtr)
    }

    internal fun currentFrameImage(directContext: DirectContext?): Image? = withGpuAccess {
        if (closed.get()) null else surfaceRing?.currentFrameImage(directContext)
    }

    internal fun setRenderUpdateListener(listener: (() -> Unit)?): Boolean {
        if (closed.get()) return false
        val nativeListener: RenderUpdateListener? = listener?.let { callback ->
            object : RenderUpdateListener {
                override fun onRenderUpdate() = callback()
            }
        }
        return mpvHandle.setRenderUpdateListener(nativeListener)
    }

    private fun restoreVideoOutput() = synchronized(pendingCommandsLock) {
        if (!closed.get() && activeSurfaces > 0 && backgroundVideoOutput) {
            // Deselecting vid around the vo change refreshes the demuxer so hardware decoding
            // restarts at a keyframe instead of falling back to software mid-GOP.
            val videoTrack = mpvHandle.getPropertyString("options/vid")?.takeIf { it != "no" }
            if (videoTrack != null) mpvHandle.setPropertyString("vid", "no")
            val restored = mpvHandle.setPropertyString("vo", "libmpv")
            if (videoTrack != null) mpvHandle.setPropertyString("vid", videoTrack)
            if (restored) backgroundVideoOutput = false
        }
    }

    internal fun acquireSurface() = synchronized(pendingCommandsLock) {
        activeSurfaces++
        if (renderContextLifecycle?.ensureReadyForLoad() == true) restoreVideoOutput()
    }

    internal fun releaseSurface() {
        val shouldRelease = synchronized(pendingCommandsLock) {
            if (activeSurfaces <= 0) return
            activeSurfaces--
            if (activeSurfaces > 0) return
            if (!closed.get()) {
                mpvHandle.setPropertyString("vo", "null")
                backgroundVideoOutput = true
                true
            } else {
                false
            }
        }
        if (shouldRelease) {
            withGpuAccess { surfaceRing?.release() }
        }
        flushPendingCommands()
    }
}

actual fun platformMPV(): MPV = MPV()
