package com.skyd.podaura.model.repository.player

import com.skyd.podaura.model.bean.history.MediaPlayHistoryBean

/** A started item with a known duration counts as finished once 20 seconds or less remain. */
internal fun isPlaybackFinished(durationSeconds: Long, positionSeconds: Long) =
    durationSeconds > 0 && positionSeconds > 0 && durationSeconds - positionSeconds <= 20

internal fun Map<String, MediaPlayHistoryBean>.playHistory(path: String, fallbackPath: String?) =
    get(path) ?: fallbackPath?.let(::get)
