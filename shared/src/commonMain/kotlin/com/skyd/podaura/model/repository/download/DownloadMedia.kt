package com.skyd.podaura.model.repository.download

import com.skyd.podaura.api.model.bean.download.AttachmentMediaKind
import com.skyd.podaura.media.MediaTypes
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.util.media.LocalMediaKind
import com.skyd.podaura.util.media.detectLocalMediaKind
import io.ktor.http.ContentType
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.fromFilePath

/** Use feed order before Room stores the attachments as an unordered relation. */
fun List<EnclosureBean>.firstDownloadableMedia(): EnclosureBean? = firstOrNull { enclosure ->
    val url = enclosure.url.downloadHttpUrl() ?: return@firstOrNull false
    val name = url.rawSegments.lastOrNull().orEmpty()
    if (ContentType.fromFilePath(name)
            .any { it.contentType == "image" || it == ContentType.Application.Pdf }
    ) {
        return@firstOrNull false
    }
    when (detectLocalMediaKind(enclosure, name)) {
        AttachmentMediaKind.Audio, AttachmentMediaKind.Video -> true
        AttachmentMediaKind.Playlist, AttachmentMediaKind.Other -> false
    }
}

internal fun detectLocalMediaKind(
    enclosure: EnclosureBean,
    name: String = runCatching { Url(enclosure.url).rawSegments.lastOrNull() }.getOrNull()
        .orEmpty(),
): AttachmentMediaKind {
    val mime = enclosure.type.orEmpty().substringBefore(';').trim().lowercase()
    val kind = if (mime in MediaTypes.genericMimeTypes) {
        val local = detectLocalMediaKind(fileName = name, mimeType = null)
        if (local == LocalMediaKind.Other) {
            val inferredMime = ContentType.fromFilePath(name).firstOrNull()?.toString()
            detectLocalMediaKind(fileName = "", mimeType = inferredMime)
        } else {
            local
        }
    } else {
        val declared = detectLocalMediaKind(fileName = "", mimeType = mime)
        if (declared.isPlayable) {
            detectLocalMediaKind(fileName = name, mimeType = mime)
        } else {
            declared
        }
    }
    return when (kind) {
        LocalMediaKind.Audio -> AttachmentMediaKind.Audio
        LocalMediaKind.Video -> AttachmentMediaKind.Video
        LocalMediaKind.Playlist -> AttachmentMediaKind.Playlist
        LocalMediaKind.Other -> AttachmentMediaKind.Other
    }
}

internal fun String.downloadHttpUrl(): Url? {
    if (!startsWith("http://", ignoreCase = true) && !startsWith("https://", ignoreCase = true)) {
        return null
    }
    if (any { it.isWhitespace() || it.isISOControl() }) return null
    // Ktor can supply a default host for URLs missing an authority.
    val authority = substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
    if (authority.isBlank() || authority.startsWith(':') || '\\' in authority) return null
    return runCatching { Url(this) }.getOrNull()?.takeIf {
        it.host.isNotBlank() && it.user == null && it.password == null &&
                it.protocol in setOf(URLProtocol.HTTP, URLProtocol.HTTPS)
    }
}
