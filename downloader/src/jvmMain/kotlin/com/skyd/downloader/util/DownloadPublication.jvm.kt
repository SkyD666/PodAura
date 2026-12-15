package com.skyd.downloader.util

import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.withScopedAccess
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

internal actual fun publishPartWithoutReplacement(
    part: PlatformFile,
    target: PlatformFile
): Boolean = part.withScopedAccess {
    target.withScopedAccess {
        publishPartWithoutReplacement(part = part.file.toPath(), target = target.file.toPath())
    }
}

internal fun publishPartWithoutReplacement(part: Path, target: Path): Boolean {
    try {
        Files.createLink(target, part)
        return true
    } catch (_: FileAlreadyExistsException) {
        return false
    } catch (error: Exception) {
        // A provider may support links while the target volume (e.g. exFAT) does not.
        if (error !is UnsupportedOperationException && error !is IOException) throw error
    }
    return try {
        // Create atomically. On failure the path may already refer to a replacement,
        // so never unlink it by name. The verified staging file remains available.
        Files.newInputStream(part).use { input ->
            Files.newOutputStream(target, CREATE_NEW).use { output -> input.copyTo(output) }
        }
        true
    } catch (_: FileAlreadyExistsException) {
        false
    } catch (error: IOException) {
        throw DownloadPublicationException(cause = error)
    }
}

internal actual fun shareFileIdentity(part: PlatformFile, target: PlatformFile): Boolean =
    part.withScopedAccess {
        target.withScopedAccess {
            val source = part.file.toPath()
            val destination = target.file.toPath()
            Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isSameFile(source, destination)
        }
    }
