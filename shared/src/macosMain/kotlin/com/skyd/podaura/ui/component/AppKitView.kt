/*
 * Copyright 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:Suppress("INVISIBLE_REFERENCE")

package com.skyd.podaura.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositeKeyHashCode
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.viewinterop.InteropContainer
import androidx.compose.ui.viewinterop.InteropView
import androidx.compose.ui.viewinterop.InteropViewHolder
import androidx.compose.ui.viewinterop.LocalInteropContainer
import androidx.compose.ui.viewinterop.TrackInteropPlacementModifierNode
import androidx.compose.ui.viewinterop.TypedInteropViewHolder
import androidx.compose.ui.viewinterop.countInteropComponentsBelow
import androidx.compose.ui.viewinterop.pointerInteropFilter
import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import platform.AppKit.NSColor
import platform.AppKit.NSEvent
import platform.AppKit.NSView
import platform.AppKit.NSWindowBelow
import platform.AppKit.fittingSize
import platform.CoreGraphics.CGPoint
import platform.Foundation.NSMakeRect
import platform.QuartzCore.CATransaction
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import kotlin.math.roundToInt

/**
 * Native AppKit view beneath Compose, revealed through a transparent cut-out.
 * When [interactive] is true, [ComposeWindow] routes AppKit pointer hit-testing to the view
 * whenever Compose hit-testing confirms no overlay or Compose control covers that point.
 * [interactive] is fixed when the native view holder is created and is not updated dynamically.
 *
 * When [backingColor] is specified, the holder paints an opaque backdrop behind the native view
 * that trails recent clip bounds by two frames (plus a 1px edge margin) so asynchronous Metal
 * presentation and subpixel rounding never reveal the default NSWindow background during scroll.
 */
@Composable
internal fun <T : NSView> AppKitView(
    factory: () -> T,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    backingColor: Color = Color.Unspecified,
    update: (T) -> Unit = {},
    onRelease: (T) -> Unit = {},
) {
    val container = LocalInteropContainer.current as AppKitInteropContainer
    InteropView(
        factory = { key ->
            AppKitViewHolder(
                factory = factory,
                appKitContainer = container,
                key = key,
                interactive = interactive,
                initialBackingColor = backingColor,
            )
        },
        modifier = modifier,
        update = { view ->
            (container.holderOfView(view) as? AppKitViewHolder<*>)?.setBackingColor(backingColor)
            update(view)
        },
        onRelease = onRelease,
    )
}

@Composable
internal fun rememberAppKitScrollForwarder(): (NSEvent) -> Unit {
    val container = LocalInteropContainer.current as AppKitInteropContainer
    return remember(container) { container::forwardScrollWheel }
}

internal class AppKitInteropContainer(
    override val root: NSView,
    private val updates: MacosViewUpdates,
    private val onForwardScrollWheel: (NSEvent) -> Unit = {},
    private val onRestoreFocus: () -> Unit = {},
) : InteropContainer {
    override var rootModifier: TrackInteropPlacementModifierNode? = null
    override val snapshotObserver = SnapshotStateObserver { scheduleUpdate(it) }
    private val holders = mutableMapOf<Any, InteropViewHolder>()

    init {
        snapshotObserver.start()
    }

    override fun contains(holder: InteropViewHolder) = holders[holder.interopView] === holder
    override fun holderOfView(view: Any) = holders[view]
    override fun scheduleUpdate(action: () -> Unit) = updates.schedule(action)

    fun hasInteractiveHolders(): Boolean =
        holders.values.any { (it as? AppKitViewHolder<*>)?.interactive == true }

    fun interactiveWrapperFor(interopView: Any): NSView? {
        val holder = holders[interopView] as? AppKitViewHolder<*> ?: return null
        if (!holder.interactive || !holder.isHitTestVisible) return null
        return holder.wrapper
    }

    fun forwardScrollWheel(event: NSEvent) {
        onForwardScrollWheel(event)
    }

    internal fun restoreFocusIfOwnedBy(wrapper: NSView) {
        val currentFirstResponder = wrapper.window?.firstResponder as? NSView ?: return
        if (currentFirstResponder === wrapper || currentFirstResponder.isDescendantOf(wrapper)) {
            onRestoreFocus()
        }
    }

    override fun place(holder: InteropViewHolder) {
        val inserted = holders.put(holder.interopView, holder) == null
        val index = countInteropComponentsBelow(holder)
        scheduleUpdate {
            if (inserted) {
                holder.insertInteropView(root, index)
            } else {
                holder.changeInteropViewIndex(root, index)
            }
        }
    }

    override fun unplace(holder: InteropViewHolder) {
        if (holders.remove(holder.interopView) != null) {
            scheduleUpdate { holder.removeInteropView(root) }
        }
    }

    fun dispose() {
        updates.flush()
        holders.values.forEach { it.removeInteropView(root) }
        holders.clear()
        snapshotObserver.stop()
        snapshotObserver.clear()
    }
}

internal class AppKitInteropRootView : NSView(NSMakeRect(0.0, 0.0, 0.0, 0.0)) {
    override fun isFlipped() = true
    override fun hitTest(point: CValue<CGPoint>): NSView? = null
}

private class AppKitInteropClipView : NSView(NSMakeRect(0.0, 0.0, 0.0, 0.0)) {
    override fun isFlipped() = true
}

private class AppKitInteropWrapperView(
    private val interactive: Boolean,
    private val hitTarget: NSView? = null,
    initialBackingColor: NSColor? = null,
) : NSView(NSMakeRect(0.0, 0.0, 0.0, 0.0)) {
    private var backingColor: NSColor? = initialBackingColor

    init {
        wantsLayer = true
        layer?.masksToBounds = true
        applyBackingColor()
    }

    override fun isFlipped() = true

    override fun wantsUpdateLayer() = true

    override fun updateLayer() {
        layer?.backgroundColor = backingColor?.CGColor
    }

    fun setBackingColor(color: NSColor?) {
        if (backingColor == color) return
        backingColor = color
        applyBackingColor()
    }

    private fun applyBackingColor() {
        layer?.backgroundColor = backingColor?.CGColor
        needsDisplay = true
    }

    override fun hitTest(point: CValue<CGPoint>): NSView? {
        if (!interactive) return null
        val target = hitTarget ?: return super.hitTest(point)
        if (target.hidden) return null
        val localPoint = convertPoint(point, fromView = superview)
        return target.hitTest(localPoint)
    }
}

private class AppKitViewHolder<T : NSView>(
    factory: () -> T,
    private val appKitContainer: AppKitInteropContainer,
    key: CompositeKeyHashCode,
    val interactive: Boolean,
    initialBackingColor: Color,
    private val clipView: AppKitInteropClipView? =
        if (initialBackingColor.isSpecified) AppKitInteropClipView() else null,
    val wrapper: AppKitInteropWrapperView = AppKitInteropWrapperView(
        interactive = interactive,
        hitTarget = clipView,
        initialBackingColor = initialBackingColor.toOpaqueNSColorOrNull(),
    ),
) : TypedInteropViewHolder<T>(factory, appKitContainer, wrapper, key) {
    private var lastRootBounds: IntRect = IntRect.Zero
    private var lastFull: IntRect = IntRect.Zero
    private var lastClip: IntRect = IntRect.Zero
    private var lastScale: Double = 1.0
    private var previousClip1: IntRect? = null
    private var previousClip2: IntRect? = null
    private var layoutGeneration = 0L
    private var removed = false

    val isHitTestVisible: Boolean
        get() = !(clipView?.hidden ?: wrapper.hidden)

    init {
        if (!interactive) {
            wrapper.setAccessibilityElement(false)
            wrapper.setAccessibilityChildren(emptyList<Any>())
        }
        if (clipView != null) {
            clipView.wantsLayer = true
            clipView.layer?.masksToBounds = true
            clipView.addSubview(interopView)
            wrapper.addSubview(clipView)
        } else {
            wrapper.addSubview(interopView)
        }
        platformModifier = Modifier
            .drawBehind {
                drawRect(Color.Transparent, blendMode = BlendMode.Clear)
            }
            .let { if (interactive) it.pointerInteropFilter(this) else it }
    }

    fun setBackingColor(color: Color) {
        wrapper.setBackingColor(color.toOpaqueNSColorOrNull())
    }

    override val measurePolicy = MeasurePolicy { _, constraints ->
        val fitting = interopView.fittingSize()
        layout(
            constraints.constrainWidth(fitting.useContents { (width * density).roundToInt() }),
            constraints.constrainHeight(fitting.useContents { (height * density).roundToInt() }),
        ) {}
    }

    override fun layoutAccordingTo(layoutCoordinates: LayoutCoordinates) {
        val root = layoutCoordinates.findRootCoordinates()
        val rootBounds = IntRect(offset = IntOffset.Zero, size = root.size)
        val full = root.localBoundingBoxOf(layoutCoordinates, clipBounds = false).roundToIntRect()
        val clip = root.localBoundingBoxOf(layoutCoordinates, clipBounds = true).roundToIntRect()
        val scale = density.density.toDouble()
        container.scheduleUpdate {
            applyLayout(
                rootBounds = rootBounds,
                full = full,
                clip = clip,
                scale = scale,
            )
        }
    }

    private fun applyLayout(
        rootBounds: IntRect,
        full: IntRect,
        clip: IntRect,
        scale: Double,
    ) {
        if (removed) return
        lastRootBounds = rootBounds
        lastFull = full
        lastClip = clip
        lastScale = scale
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        try {
            if (interactive && clip.isEmpty) {
                appKitContainer.restoreFocusIfOwnedBy(wrapper)
            }
            if (clipView != null) {
                val clipChanged = previousClip1 != null && previousClip1 != clip
                val trail1 = previousClip1 ?: clip
                val trail2 = previousClip2 ?: trail1
                val trailUnion = unionNonEmpty(
                    a = unionNonEmpty(a = clip, b = trail1),
                    b = trail2,
                )
                val backdropRect = trailUnion.inflateClamped(
                    margin = BACKDROP_EDGE_MARGIN_PX,
                    bounds = rootBounds,
                )
                val settledRect = clip.inflateClamped(
                    margin = BACKDROP_EDGE_MARGIN_PX,
                    bounds = rootBounds,
                )
                if (previousClip1 == null || clipChanged) {
                    previousClip2 = trail1
                    previousClip1 = clip
                }

                wrapper.hidden = backdropRect.isEmpty
                wrapper.setFrame(
                    NSMakeRect(
                        backdropRect.left / scale,
                        backdropRect.top / scale,
                        backdropRect.width / scale,
                        backdropRect.height / scale,
                    )
                )
                clipView.hidden = clip.isEmpty
                clipView.setFrame(
                    NSMakeRect(
                        (clip.left - backdropRect.left) / scale,
                        (clip.top - backdropRect.top) / scale,
                        clip.width / scale,
                        clip.height / scale,
                    )
                )
                if (backdropRect != settledRect) {
                    val generation = ++layoutGeneration
                    scheduleBackdropSettle(generation)
                }
            } else {
                wrapper.hidden = clip.isEmpty
                wrapper.setFrame(
                    NSMakeRect(
                        clip.left / scale,
                        clip.top / scale,
                        clip.width / scale,
                        clip.height / scale,
                    )
                )
            }
            // Keep the full view size when scrolling clips part of the interop node.
            interopView.setFrame(
                NSMakeRect(
                    (full.left - clip.left) / scale,
                    (full.top - clip.top) / scale,
                    full.width / scale,
                    full.height / scale,
                )
            )
            interopView.layer?.contentsScale = scale
        } finally {
            CATransaction.commit()
        }
    }

    private fun scheduleBackdropSettle(generation: Long) {
        if (removed) return
        val deadline = dispatch_time(DISPATCH_TIME_NOW, BACKDROP_SETTLE_DELAY_NS)
        dispatch_after(deadline, dispatch_get_main_queue()) {
            if (removed || layoutGeneration != generation) return@dispatch_after
            container.scheduleUpdate {
                if (removed || layoutGeneration != generation) return@scheduleUpdate
                previousClip1 = lastClip
                previousClip2 = lastClip
                applyLayout(
                    rootBounds = lastRootBounds,
                    full = lastFull,
                    clip = lastClip,
                    scale = lastScale,
                )
            }
        }
    }

    override fun insertInteropView(root: Any, index: Int) {
        changeInteropViewIndex(root, index)
        super.insertInteropView(root, index)
    }

    override fun changeInteropViewIndex(root: Any, index: Int) {
        val target = root as NSView
        val above =
            target.subviews.filterIsInstance<NSView>().filter { it != wrapper }.getOrNull(index)
        if (above == null) {
            target.addSubview(wrapper)
        } else {
            target.addSubview(wrapper, positioned = NSWindowBelow, relativeTo = above)
        }
    }

    override fun removeInteropView(root: Any) {
        removed = true
        if (interactive) {
            appKitContainer.restoreFocusIfOwnedBy(wrapper)
        }
        wrapper.removeFromSuperview()
        super.removeInteropView(root)
    }

    override fun dispatchToView(pointerEvent: PointerEvent) = Unit

    private companion object {
        const val BACKDROP_EDGE_MARGIN_PX = 1
        const val BACKDROP_SETTLE_DELAY_NS = 50_000_000L
    }
}

private fun Color.toOpaqueNSColorOrNull(): NSColor? {
    if (!isSpecified) return null
    val srgb = convert(ColorSpaces.Srgb)
    return NSColor.colorWithSRGBRed(
        red = srgb.red.toDouble(),
        green = srgb.green.toDouble(),
        blue = srgb.blue.toDouble(),
        alpha = 1.0,
    )
}

private fun unionNonEmpty(a: IntRect, b: IntRect): IntRect = when {
    a.isEmpty -> b
    b.isEmpty -> a
    else -> IntRect(
        left = minOf(a.left, b.left),
        top = minOf(a.top, b.top),
        right = maxOf(a.right, b.right),
        bottom = maxOf(a.bottom, b.bottom),
    )
}

private fun IntRect.inflateClamped(margin: Int, bounds: IntRect): IntRect {
    if (isEmpty || bounds.isEmpty) return IntRect.Zero
    return IntRect(
        left = (left - margin).coerceAtLeast(bounds.left),
        top = (top - margin).coerceAtLeast(bounds.top),
        right = (right + margin).coerceAtMost(bounds.right),
        bottom = (bottom + margin).coerceAtMost(bounds.bottom),
    )
}
