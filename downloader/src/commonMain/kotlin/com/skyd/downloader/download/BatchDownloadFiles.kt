package com.skyd.downloader.download

import co.touchlab.kermit.Logger
import com.skyd.downloader.Status
import com.skyd.downloader.db.DownloadDao
import com.skyd.downloader.db.DownloadEntity
import com.skyd.downloader.util.DownloadPublicationException
import com.skyd.downloader.util.FileUtil
import com.skyd.downloader.util.publishPartWithoutReplacement
import com.skyd.downloader.util.shareFileIdentity
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.size
import io.github.vinceglb.filekit.source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import org.kotlincrypto.hash.md.MD5
import kotlin.uuid.Uuid

internal class BatchDownloadFiles(
    entity: DownloadEntity,
    private val savePublication: suspend (digest: String?, totalBytes: Long) -> Unit,
    private val clearPublication: suspend () -> Unit = {},
) : DownloadTaskFiles(entity) {
    private val staged =
        PlatformFile(PlatformFile(entity.path), ".podaura-download-${entity.id}.part")
    // The destination can be taken after the response arrives but before publication.
    private var reclaim: (suspend (String) -> Boolean)? = null

    override suspend fun partial(fileName: String): PlatformFile = staged

    override suspend fun discardPartial(fileName: String) {
        staged.delete(mustExist = false)
    }

    override suspend fun publish(fileName: String, totalBytes: Long) {
        savePublication(digest(), totalBytes)
        publishVerifiedPart(fileName)
    }

    override suspend fun claimDestination(
        fileName: String,
        resuming: Boolean,
        claim: suspend (String) -> Boolean,
    ): String? {
        val canRename = entity.requestedFileName.isEmpty() && !resuming
        reclaim = if (canRename) claim else null

        suspend fun claimFreeName(name: String): Boolean =
            (!canRename || name.encodeToByteArray().size <= MAX_FILE_NAME_BYTES) &&
                    !FileUtil.finalFileExists(entity.path, name) && claim(name)

        if (claimFreeName(fileName)) return fileName
        if (!canRename) return null

        // A CDN may redirect every episode to the same basename. Reuse the reserved
        // name from the source URL only when it preserves the response's file type.
        val original = entity.fileName
        val sameExtension = original.substringAfterLast('.', "").equals(
            fileName.substringAfterLast('.', ""),
            ignoreCase = true,
        )
        if (!entity.fileNameResolved && original != fileName && sameExtension && claimFreeName(original)) {
            return original
        }
        repeat(RESPONSE_NAME_ATTEMPTS) {
            val alternative = suffixedBatchFileName(fileName)
            if (claimFreeName(alternative)) return alternative
        }
        return null
    }

    override suspend fun recover(claim: suspend (TransferResponseMetadata) -> String): Long? {
        val expected = entity.publicationDigest ?: return null
        val totalBytes = entity.downloadedBytes
        if (!matchesPreparedPart(expected)) {
            // Unlink before retrying because the changed staging file may still share a published inode.
            discardPartial(entity.fileName)
            savePublication(null, totalBytes)
            return null
        }
        if (sharesPublishedFileIdentity()) return totalBytes
        val name = claim(
            TransferResponseMetadata(
                suggestedFileName = null,
                eTag = entity.eTag,
                lastModified = entity.lastModified,
                finalUrl = entity.finalUrl,
                totalBytes = totalBytes,
            )
        )
        publishVerifiedPart(name)
        return totalBytes
    }

    override suspend fun finish() {
        try {
            discardPartial(entity.fileName)
            clearPublication()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.e(throwable = error) { "Unable to clean completed download staging" }
        }
    }

    override suspend fun discardCancelled() {
        if (!matchesPublishedFile()) discardPartial(entity.fileName)
    }

    override suspend fun ownsDestination(): Boolean =
        entity.status == Status.Success.name || matchesPublishedFile()

    private suspend fun publishVerifiedPart(fileName: String) {
        if (tryPublish(fileName)) return
        val alternative = reclaim?.let { claim ->
            claimDestination(fileName = fileName, resuming = false, claim = claim)
        }
        if (alternative != null && tryPublish(alternative)) return
        throw DownloadFailure(
            code = DownloadFailureCode.DestinationConflict,
            message = "The download destination already exists",
            retryable = false,
        )
    }

    private suspend fun tryPublish(fileName: String): Boolean {
        return try {
            withContext(Dispatchers.IO + NonCancellable) {
                val target = FileUtil.finalFile(entity.path, fileName)
                publishPartWithoutReplacement(part = staged, target = target)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw DownloadFailure(
                code = DownloadFailureCode.Storage,
                message = (error as? DownloadPublicationException)?.message
                    ?: "Unable to save the downloaded file",
                retryable = false,
                cause = error,
            )
        }
    }

    private suspend fun matchesPublishedFile(): Boolean {
        val expected = entity.publicationDigest ?: return false
        return matchesPreparedPart(expected) && sharesPublishedFileIdentity()
    }

    private suspend fun sharesPublishedFileIdentity(): Boolean = withContext(Dispatchers.IO) {
        try {
            shareFileIdentity(
                part = staged,
                target = FileUtil.finalFile(entity.path, entity.fileName)
            )
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun matchesPreparedPart(expected: String): Boolean = try {
        staged.exists() && staged.size() == entity.downloadedBytes && digest() == expected
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun digest(): String = withContext(Dispatchers.IO) {
        val digest = MD5()
        val buffer = Buffer()
        staged.source().use { source ->
            while (source.readAtMostTo(buffer, 64L * 1024) != -1L) {
                digest.update(buffer.readByteArray())
            }
        }
        digest.digest().toHexString()
    }

    private companion object {
        const val RESPONSE_NAME_ATTEMPTS = 8
        const val MAX_FILE_NAME_BYTES = 255
        val log = Logger.withTag("BatchDownloadFiles")
    }
}

internal fun downloadTaskFiles(entity: DownloadEntity, dao: DownloadDao): DownloadTaskFiles {
    if (!entity.exclusiveTarget) {
        return DownloadTaskFiles(entity)
    }
    return BatchDownloadFiles(
        entity = entity,
        savePublication = { digest, totalBytes ->
            if (dao.setPublication(
                    id = entity.id,
                    attemptId = entity.attemptId,
                    digest = digest,
                    totalBytes = totalBytes,
                ) == 0
            ) {
                throw CancellationException("Download attempt is no longer current")
            }
        },
        clearPublication = {
            dao.clearCompletedPublication(id = entity.id, attemptId = entity.attemptId)
        },
    )
}

internal suspend fun cleanCompletedDownloadFiles(dao: DownloadDao, automaticOnly: Boolean = false) {
    for (entity in dao.findUncleanedPublications()) {
        if (automaticOnly && !entity.automatic) {
            continue
        }
        downloadTaskFiles(entity = entity, dao = dao).finish()
    }
}

internal val DownloadEntity.readyForStartupScheduling: Boolean
    get() = attemptId.isNotBlank() && (status == Status.Queued.name || publicationDigest != null)

internal val DownloadEntity.resumeInterruptedAtStartup: Boolean
    get() = batchId != null && readyForStartupScheduling

internal fun suffixedBatchFileName(fileName: String): String {
    val suffix = "-${Uuid.random().toHexString().take(8)}"
    val extension = fileName.substringAfterLast('.', "")
    // Budget in UTF-8 bytes so the generated name also fits byte-limited filesystems.
    val budget = FileUtil.MAX_FILE_NAME_LENGTH - suffix.length
    val ending = if (extension.isEmpty()) "" else ".${extension.takeUtf8Bytes(budget - 2)}"
    val stem = fileName.substringBeforeLast('.').takeUtf8Bytes(budget - ending.encodeToByteArray().size)
    return FileUtil.sanitizeFileName("$stem$suffix$ending")
}

private fun String.takeUtf8Bytes(limit: Int): String {
    val bytes = encodeToByteArray()
    if (bytes.size <= limit) return this
    var end = limit
    // A continuation byte means the cut falls inside a multi-byte character.
    while (end > 0 && bytes[end].toInt() and 0xC0 == 0x80) end--
    return bytes.decodeToString(endIndex = end)
}
