package com.skyd.podaura.nano.capabilities.downloads.model

import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.core.CapabilityRecord
import kotlinx.serialization.json.Json

internal object DownloadHistoryCodec : AssistantHistoryCodec {
    override val capabilityId = "downloads"
    private val json = Json { ignoreUnknownKeys = true }

    override fun encodeContent(content: AssistantContent): CapabilityRecord? {
        if (content !is DownloadContent) return null
        return CapabilityRecord(
            capabilityId = capabilityId,
            version = 1,
            payload = json.encodeToString(content),
            fallback = content.historySnapshot().summary,
        )
    }

    override fun decodeContent(record: CapabilityRecord): AssistantContent {
        require(record.version == 1)
        return json.decodeFromString<DownloadContent>(record.payload)
    }

    fun retainedBytes(content: DownloadContent): Int =
        json.encodeToString(encodeContent(content)).encodeToByteArray().size
}
