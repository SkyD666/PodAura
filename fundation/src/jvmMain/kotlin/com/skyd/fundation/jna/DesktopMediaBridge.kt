package com.skyd.fundation.jna

import co.touchlab.kermit.Logger
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import java.lang.ref.Reference
import javax.swing.Timer

sealed interface NativeMediaCommand {
    data object Play : NativeMediaCommand
    data object Pause : NativeMediaCommand
    data object TogglePlayPause : NativeMediaCommand
    data object Previous : NativeMediaCommand
    data object Next : NativeMediaCommand
    data class ChangePlaybackPosition(val positionSeconds: Double) : NativeMediaCommand
}

enum class NativePlaybackState(val nativeValue: Int) {
    Playing(1),
    Paused(2),
    Stopped(3),
}

enum class NativeMediaType(val nativeValue: Int) {
    Audio(1),
    Video(2),
}

data class NativeMediaArtwork(
    val id: String,
    val pngBytes: ByteArray,
    val width: Int,
    val height: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NativeMediaArtwork) return false

        return id == other.id &&
                width == other.width &&
                height == other.height &&
                pngBytes.contentEquals(other.pngBytes)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + pngBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        return result
    }
}

data class NativeNowPlayingInfo(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationSeconds: Double?,
    val elapsedSeconds: Double?,
    val playbackRate: Double,
    val defaultPlaybackRate: Double,
    val queueIndex: Int?,
    val queueCount: Int?,
    val mediaType: NativeMediaType,
    val playbackState: NativePlaybackState,
    val artwork: NativeMediaArtwork?,
)

data class NativeCommandAvailability(
    val canPlay: Boolean,
    val canPause: Boolean,
    val canTogglePlayPause: Boolean,
    val canGoPrevious: Boolean,
    val canGoNext: Boolean,
    val canChangePlaybackPosition: Boolean,
)

data class NativeTaskbarTooltips(
    val previous: String,
    val play: String,
    val pause: String,
    val next: String,
)

interface NativeMediaWindowRegistration : AutoCloseable {
    fun updateTooltips(tooltips: NativeTaskbarTooltips)
}

interface NativeMediaSession : AutoCloseable {
    fun attachWindow(
        windowHandle: Long,
        isMainWindow: Boolean,
        tooltips: NativeTaskbarTooltips,
    ): NativeMediaWindowRegistration

    fun update(
        info: NativeNowPlayingInfo,
        commandAvailability: NativeCommandAvailability,
    )

    fun clear()
}

/** Shared JNA bridge for the macOS MediaPlayer and Windows SMTC/taskbar shims. */
object DesktopMediaBridge {
    private const val MAC_API_VERSION = 1
    private const val WINDOWS_API_VERSION = 2
    private const val COMMAND_DISPATCH_INTERVAL_MS = 50
    private const val COMMAND_RESULT_FAILED = -1
    private const val COMMAND_RESULT_NO_ACTION = 0
    private const val COMMAND_RESULT_SUCCESS = 1

    private val logger = Logger.withTag("DesktopMediaBridge")
    private val lock = Any()
    private var activeSession: Session? = null

    private val macLibrary: MacMediaPlayerLibrary by lazy {
        DesktopNativeLibrary.load(
            baseName = "podaura_media_player",
            fileName = "libpodaura_media_player.dylib",
            type = MacMediaPlayerLibrary::class.java,
        ).also { loaded ->
            check(loaded.podaura_media_player_api_version() == MAC_API_VERSION) {
                "Unsupported PodAura macOS media shim API version"
            }
        }
    }

    private val windowsLibrary: WindowsMediaPlayerLibrary by lazy {
        DesktopNativeLibrary.load(
            baseName = "podaura_windows_media_player",
            fileName = "podaura_windows_media_player.dll",
            type = WindowsMediaPlayerLibrary::class.java,
        ).also { loaded ->
            check(loaded.podaura_windows_media_player_api_version() == WINDOWS_API_VERSION) {
                "Unsupported PodAura Windows media shim API version"
            }
        }
    }

    val isSupported: Boolean
        get() = platform == Platform.macOS_Jvm || platform == Platform.Windows

    val supportsWindowControls: Boolean
        get() = platform == Platform.Windows

    fun ensureWindowsAppIdentity() {
        check(platform == Platform.Windows) {
            "Windows application identity registration is only supported on Windows"
        }
        check(windowsLibrary.podaura_windows_media_player_ensure_app_identity() != 0) {
            "The native Windows application identity could not be registered: " +
                    windowsLibrary.podaura_windows_media_player_last_error()
        }
    }

    fun openSession(
        commandHandler: (NativeMediaCommand) -> Boolean,
    ): NativeMediaSession = synchronized(lock) {
        val isWindows = when (platform) {
            Platform.macOS_Jvm -> false
            Platform.Windows -> true
            else -> error("Unsupported desktop media session platform: $platform")
        }
        val label = if (isWindows) "Windows" else "macOS"
        check(activeSession == null) { "A $label media session is already active" }
        val callback = NativeMediaCommandCallback { command, positionSeconds ->
            handleRemoteCommand(
                handler = commandHandler,
                command = command,
                positionSeconds = positionSeconds,
            )
        }
        val handle = checkNotNull(
            if (isWindows) {
                windowsLibrary.podaura_windows_media_session_create(callback)
            } else {
                macLibrary.podaura_media_session_create(callback)
            }
        ) { "The native $label media session could not be created" }
        Session(
            isWindows = isWindows,
            handle = handle,
            callback = callback,
        ).also { session ->
            activeSession = session
            session.startCommandDispatcher()
        }
    }

    private fun handleRemoteCommand(
        handler: (NativeMediaCommand) -> Boolean,
        command: Int,
        positionSeconds: Double,
    ): Int = try {
        val remoteCommand = when (command) {
            1 -> NativeMediaCommand.Play
            2 -> NativeMediaCommand.Pause
            3 -> NativeMediaCommand.TogglePlayPause
            4 -> NativeMediaCommand.Previous
            5 -> NativeMediaCommand.Next
            6 -> {
                if (!positionSeconds.isFinite()) return COMMAND_RESULT_FAILED
                NativeMediaCommand.ChangePlaybackPosition(positionSeconds)
            }

            else -> return COMMAND_RESULT_FAILED
        }
        if (handler(remoteCommand)) COMMAND_RESULT_SUCCESS else COMMAND_RESULT_NO_ACTION
    } catch (throwable: Throwable) {
        logger.e(throwable = throwable) { "Remote media command failed" }
        COMMAND_RESULT_FAILED
    }

    private class Session(
        private val isWindows: Boolean,
        val handle: Pointer,
        @Suppress("unused") private val callback: NativeMediaCommandCallback,
    ) : NativeMediaSession {
        private val label = if (isWindows) "Windows" else "macOS"
        private val commandDispatcher: Timer? = if (isWindows) {
            Timer(COMMAND_DISPATCH_INTERVAL_MS) {
                synchronized(lock) {
                    if (activeSession === this) {
                        windowsLibrary.podaura_windows_media_session_dispatch_pending(handle)
                    }
                }
            }.apply {
                isCoalesce = true
            }
        } else {
            null
        }

        fun startCommandDispatcher() {
            commandDispatcher?.start()
        }

        override fun attachWindow(
            windowHandle: Long,
            isMainWindow: Boolean,
            tooltips: NativeTaskbarTooltips,
        ): NativeMediaWindowRegistration = synchronized(lock) {
            if (!isWindows) {
                throw UnsupportedOperationException(
                    "Taskbar media window controls are only supported on Windows"
                )
            }
            check(activeSession === this) { "The Windows media session is not active" }
            check(windowHandle != 0L) { "A valid native window handle is required" }
            val nativeTooltips = tooltips.toNative().apply(Structure::write)
            check(
                windowsLibrary.podaura_windows_media_session_attach_window(
                    session = handle,
                    windowHandle = Pointer(windowHandle),
                    isMainWindow = isMainWindow.toNativeFlag(),
                    tooltips = nativeTooltips,
                ) != 0
            ) {
                "The native Windows media window could not be attached: " +
                        windowsLibrary.podaura_windows_media_player_last_error()
            }
            WindowRegistration(session = this, windowHandle = windowHandle)
        }

        override fun update(
            info: NativeNowPlayingInfo,
            commandAvailability: NativeCommandAvailability,
        ) {
            synchronized(lock) {
                if (activeSession !== this) return
                val artworkBytes = info.artwork?.pngBytes?.takeIf(ByteArray::isNotEmpty)
                val artworkMemory = artworkBytes?.let { bytes ->
                    Memory(bytes.size.toLong()).apply { write(0L, bytes, 0, bytes.size) }
                }
                val nativeInfo = info.toNative(
                    artworkMemory = artworkMemory,
                    artworkLength = artworkBytes?.size?.toLong() ?: 0L,
                )
                val nativeAvailability = commandAvailability.toNative().apply(Structure::write)
                val updated = try {
                    if (isWindows) {
                        windowsLibrary.podaura_windows_media_session_update(
                            session = handle,
                            info = nativeInfo,
                            availability = nativeAvailability,
                        )
                    } else {
                        macLibrary.podaura_media_session_update(
                            session = handle,
                            info = nativeInfo,
                            availability = nativeAvailability,
                        )
                    }
                } finally {
                    Reference.reachabilityFence(artworkMemory)
                }
                check(updated != 0) { "The native $label media session update failed" }
            }
        }

        override fun clear() {
            synchronized(lock) {
                if (activeSession !== this) return
                val cleared = if (isWindows) {
                    windowsLibrary.podaura_windows_media_session_clear(handle)
                } else {
                    macLibrary.podaura_media_session_clear(handle)
                }
                check(cleared != 0) { "The native $label media session clear failed" }
            }
        }

        override fun close() {
            synchronized(lock) {
                if (activeSession !== this) return
                commandDispatcher?.stop()
                activeSession = null
                val destroyed = if (isWindows) {
                    windowsLibrary.podaura_windows_media_session_destroy(handle)
                } else {
                    macLibrary.podaura_media_session_destroy(handle)
                }
                check(destroyed != 0) { "The native $label media session destruction failed" }
            }
        }
    }

    private class WindowRegistration(
        private val session: Session,
        private val windowHandle: Long,
    ) : NativeMediaWindowRegistration {
        private var closed = false

        override fun updateTooltips(tooltips: NativeTaskbarTooltips) {
            synchronized(lock) {
                if (activeSession !== session || closed) return
                val nativeTooltips = tooltips.toNative().apply(Structure::write)
                check(
                    windowsLibrary.podaura_windows_media_session_update_window(
                        session = session.handle,
                        windowHandle = Pointer(windowHandle),
                        tooltips = nativeTooltips,
                    ) != 0
                ) { "The native Windows taskbar tooltips could not be updated" }
            }
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                if (activeSession !== session) return
                check(
                    windowsLibrary.podaura_windows_media_session_detach_window(
                        session = session.handle,
                        windowHandle = Pointer(windowHandle),
                    ) != 0
                ) { "The native Windows media window could not be detached" }
            }
        }
    }
}

private fun NativeNowPlayingInfo.toNative(
    artworkMemory: Memory?,
    artworkLength: Long,
): NativeNowPlayingInfoStruct {
    val duration = durationSeconds?.takeIf(Double::isFinite)
    val elapsedTime = elapsedSeconds?.takeIf(Double::isFinite)
    return NativeNowPlayingInfoStruct().apply {
        title = this@toNative.title
        artist = this@toNative.artist
        album = this@toNative.album
        hasDuration = (duration != null).toNativeFlag()
        durationSeconds = duration ?: 0.0
        hasElapsedTime = (elapsedTime != null).toNativeFlag()
        elapsedSeconds = elapsedTime ?: 0.0
        playbackRate = this@toNative.playbackRate
        defaultPlaybackRate = this@toNative.defaultPlaybackRate
        hasQueueIndex = (this@toNative.queueIndex != null).toNativeFlag()
        queueIndex = this@toNative.queueIndex?.toLong() ?: 0L
        hasQueueCount = (this@toNative.queueCount != null).toNativeFlag()
        queueCount = this@toNative.queueCount?.toLong() ?: 0L
        mediaType = this@toNative.mediaType.nativeValue
        playbackState = this@toNative.playbackState.nativeValue
        artworkId = artwork?.id
        artworkPointer = artworkMemory
        this.artworkLength = artworkLength
        artworkWidth = artwork?.width ?: 0
        artworkHeight = artwork?.height ?: 0
        write()
    }
}

private fun NativeCommandAvailability.toNative() = NativeCommandAvailabilityStruct().apply {
    canPlay = this@toNative.canPlay.toNativeFlag()
    canPause = this@toNative.canPause.toNativeFlag()
    canTogglePlayPause = this@toNative.canTogglePlayPause.toNativeFlag()
    canGoPrevious = this@toNative.canGoPrevious.toNativeFlag()
    canGoNext = this@toNative.canGoNext.toNativeFlag()
    canChangePlaybackPosition = this@toNative.canChangePlaybackPosition.toNativeFlag()
}

private fun NativeTaskbarTooltips.toNative() = NativeTaskbarTooltipsStruct().apply {
    previous = WString(this@toNative.previous)
    play = WString(this@toNative.play)
    pause = WString(this@toNative.pause)
    next = WString(this@toNative.next)
}

private fun Boolean.toNativeFlag(): Int = if (this) 1 else 0

internal fun interface NativeMediaCommandCallback : Callback {
    fun invoke(command: Int, positionSeconds: Double): Int
}

internal interface MacMediaPlayerLibrary : Library {
    fun podaura_media_player_api_version(): Int
    fun podaura_media_session_create(callback: NativeMediaCommandCallback): Pointer?
    fun podaura_media_session_update(
        session: Pointer,
        info: NativeNowPlayingInfoStruct,
        availability: NativeCommandAvailabilityStruct,
    ): Int

    fun podaura_media_session_clear(session: Pointer): Int
    fun podaura_media_session_destroy(session: Pointer): Int
}

internal interface WindowsMediaPlayerLibrary : Library {
    fun podaura_windows_media_player_api_version(): Int
    fun podaura_windows_media_player_last_error(): String?
    fun podaura_windows_media_player_ensure_app_identity(): Int
    fun podaura_windows_media_session_create(callback: NativeMediaCommandCallback): Pointer?
    fun podaura_windows_media_session_attach_window(
        session: Pointer,
        windowHandle: Pointer,
        isMainWindow: Int,
        tooltips: NativeTaskbarTooltipsStruct,
    ): Int

    fun podaura_windows_media_session_update_window(
        session: Pointer,
        windowHandle: Pointer,
        tooltips: NativeTaskbarTooltipsStruct,
    ): Int

    fun podaura_windows_media_session_detach_window(
        session: Pointer,
        windowHandle: Pointer,
    ): Int

    fun podaura_windows_media_session_update(
        session: Pointer,
        info: NativeNowPlayingInfoStruct,
        availability: NativeCommandAvailabilityStruct,
    ): Int

    fun podaura_windows_media_session_dispatch_pending(session: Pointer): Int
    fun podaura_windows_media_session_clear(session: Pointer): Int
    fun podaura_windows_media_session_destroy(session: Pointer): Int
}

@Structure.FieldOrder(
    "title",
    "artist",
    "album",
    "hasDuration",
    "durationSeconds",
    "hasElapsedTime",
    "elapsedSeconds",
    "playbackRate",
    "defaultPlaybackRate",
    "hasQueueIndex",
    "queueIndex",
    "hasQueueCount",
    "queueCount",
    "mediaType",
    "playbackState",
    "artworkId",
    "artworkPointer",
    "artworkLength",
    "artworkWidth",
    "artworkHeight",
)
internal class NativeNowPlayingInfoStruct : Structure() {
    @JvmField
    var title: String? = null
    @JvmField
    var artist: String? = null
    @JvmField
    var album: String? = null
    @JvmField
    var hasDuration: Int = 0
    @JvmField
    var durationSeconds: Double = 0.0
    @JvmField
    var hasElapsedTime: Int = 0
    @JvmField
    var elapsedSeconds: Double = 0.0
    @JvmField
    var playbackRate: Double = 0.0
    @JvmField
    var defaultPlaybackRate: Double = 0.0
    @JvmField
    var hasQueueIndex: Int = 0
    @JvmField
    var queueIndex: Long = 0L
    @JvmField
    var hasQueueCount: Int = 0
    @JvmField
    var queueCount: Long = 0L
    @JvmField
    var mediaType: Int = 0
    @JvmField
    var playbackState: Int = 0
    @JvmField
    var artworkId: String? = null
    @JvmField
    var artworkPointer: Pointer? = null
    @JvmField
    var artworkLength: Long = 0L
    @JvmField
    var artworkWidth: Int = 0
    @JvmField
    var artworkHeight: Int = 0

    init {
        setStringEncoding(Charsets.UTF_8.name())
    }
}

@Structure.FieldOrder(
    "canPlay",
    "canPause",
    "canTogglePlayPause",
    "canGoPrevious",
    "canGoNext",
    "canChangePlaybackPosition",
)
internal class NativeCommandAvailabilityStruct : Structure() {
    @JvmField
    var canPlay: Int = 0
    @JvmField
    var canPause: Int = 0
    @JvmField
    var canTogglePlayPause: Int = 0
    @JvmField
    var canGoPrevious: Int = 0
    @JvmField
    var canGoNext: Int = 0
    @JvmField
    var canChangePlaybackPosition: Int = 0
}

@Structure.FieldOrder("previous", "play", "pause", "next")
internal class NativeTaskbarTooltipsStruct : Structure() {
    @JvmField
    var previous: WString? = null
    @JvmField
    var play: WString? = null
    @JvmField
    var pause: WString? = null
    @JvmField
    var next: WString? = null
}
