package com.skyd.podaura.ui.player.media

import coil3.PlatformContext
import com.skyd.podaura.ui.component.imageLoaderBuilder
import com.skyd.podaura.ui.player.coordinator.PlayerCoordinator
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.AppKit.NSImage
import platform.Foundation.NSData
import platform.Foundation.NSMakeSize
import platform.Foundation.create
import platform.MediaPlayer.MPMediaItemArtwork

/** Owns the macOS adapter and image loader for the lifetime of the player session. */
internal class MacosMediaSession(
    coordinator: PlayerCoordinator,
    onArtwork: (NSImage?) -> Unit,
) : AutoCloseable {
    private val imageLoader = lazy { PlatformContext.INSTANCE.imageLoaderBuilder().build() }
    private val manager = SystemMediaSessionManager(
        playerState = coordinator.playerState,
        commandSink = coordinator::onCommand,
        adapter = createMacosMediaSessionAdapter(onArtwork),
        artworkLoader = { source -> loadAppleArtwork(source, imageLoader.value) },
    )

    override fun close() {
        manager.close()
        if (imageLoader.isInitialized()) imageLoader.value.shutdown()
    }
}

internal fun createMacosMediaSessionAdapter(
    onArtwork: (NSImage?) -> Unit = {},
): AppleMediaSessionAdapter = AppleMediaSessionAdapter(
    createArtwork = { data ->
        val image = runCatching {
            data.pngBytes.usePinned {
                NSImage(
                    data = NSData.create(
                        bytes = it.addressOf(0),
                        length = data.pngBytes.size.toULong(),
                    )
                )
            }
        }.getOrNull() ?: return@AppleMediaSessionAdapter null
        onArtwork(image)
        MPMediaItemArtwork(
            NSMakeSize(
                w = data.width.toDouble(),
                h = data.height.toDouble(),
            )
        ) { requested ->
            val size = requested.useContents {
                NSMakeSize(
                    w = width.takeIf { it.isFinite() && it > 0.0 }
                        ?.coerceAtMost(data.width.toDouble())
                        ?: data.width.toDouble(),
                    h = height.takeIf { it.isFinite() && it > 0.0 }
                        ?.coerceAtMost(data.height.toDouble())
                        ?: data.height.toDouble(),
                )
            }
            // MediaPlayer's bindings expose NSImage as an Objective-C forward declaration.
            (image.copy() as NSImage).apply { setSize(size) } as objcnames.classes.NSImage
        }
    },
    onArtworkCleared = { onArtwork(null) },
)
