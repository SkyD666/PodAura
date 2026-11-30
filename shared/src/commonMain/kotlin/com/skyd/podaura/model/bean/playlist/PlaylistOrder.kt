package com.skyd.podaura.model.bean.playlist

import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit

internal val PlaylistEdit.requestedPosition: MediaPosition?
    get() = when (this) {
        is PlaylistEdit.Add -> position
        is PlaylistEdit.Move -> position
        is PlaylistEdit.Remove, is PlaylistEdit.Sort -> null
    }

/** Moves identities, so stale indices cannot move a different item after a deletion. */
internal fun movePlaylistItem(order: List<String>, from: String, to: String): List<String> {
    // A drag uses the destination's original slot, even when dragging down.
    val moved = movePlaylistItems(
        order = order,
        urls = listOf(from),
        mediaUrl = { it },
        insertionIndex = { order.indexOf(to) },
    )
    return requireNotNull(moved) { "The playlist changed during the drag" }
}

/** Moves the first occurrence of each requested URL, in selection order. */
internal inline fun <T> movePlaylistItems(
    order: List<T>,
    urls: List<String>,
    mediaUrl: (T) -> String,
    insertionIndex: (List<T>) -> Int,
): List<T>? {
    val requested = urls.toSet()
    val selected = mutableMapOf<String, T>()
    val remaining = ArrayList<T>(order.size)
    for (item in order) {
        val url = mediaUrl(item)
        if (url in requested && url !in selected) {
            selected[url] = item
        } else {
            remaining.add(item)
        }
    }
    if (selected.size != requested.size) return null
    val index = insertionIndex(remaining)
    if (index !in 0..remaining.size) return null
    remaining.addAll(index, requested.map(selected::getValue))
    return remaining
}

/** Only shared items exchange slots; additions and removals are never propagated by a reorder. */
internal fun mergePlaylistOrder(existing: List<String>, ordered: List<String>): List<String> {
    val existingSet = existing.toSet()
    val shared = ordered.filter { it in existingSet }.distinct()
    val sharedSet = shared.toSet()
    val iterator = shared.iterator()
    return existing.map { if (it in sharedSet) iterator.next() else it }
}
