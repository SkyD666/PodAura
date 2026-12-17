package com.skyd.podaura.api.model.bean.download

data class DownloadArticle(
    val articleId: String,
    val title: String,
    val feedUrl: String,
    val attachments: List<DownloadAttachment>,
)

data class DownloadAttachment(
    val url: String,
    val type: String?,
    val length: Long,
    val mediaKind: AttachmentMediaKind,
) {
    val isMedia: Boolean get() = mediaKind != AttachmentMediaKind.Other
}

enum class AttachmentMediaKind { Audio, Video, Playlist, Other }
