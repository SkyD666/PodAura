package com.skyd.podaura.nano.model.bean

import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.UnreadableContent

/** Only a new attachment supplies an encoder. The store calls it when the payload is missing. */
internal interface AttachedContent : AssistantContent {
    fun compactForStorage(): AttachedContent
    val attachmentId: String?
    val encodeAttachment: (() -> String)?
}

internal class TurnAttachments(content: AssistantContent?) {
    val entries = mutableMapOf<String, (() -> String)?>()
    var complete = true
        private set

    init {
        collect(content)
    }

    private fun collect(content: AssistantContent?) {
        when (content) {
            is AttachedContent -> content.attachmentId?.let { id ->
                if (entries[id] == null) entries[id] = content.encodeAttachment
            }

            is UnreadableContent -> complete = false
            is AssistantReplyContent -> {
                content.parts.forEach(::collect)
                collect(content.reference)
                content.savedResults.forEach(::collect)
            }
        }
    }
}
