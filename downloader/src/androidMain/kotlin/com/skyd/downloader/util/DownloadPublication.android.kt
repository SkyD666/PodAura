package com.skyd.downloader.util

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.path
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

internal actual fun publishPartWithoutReplacement(
    part: PlatformFile,
    target: PlatformFile
): Boolean = try {
    try {
        Os.link(part.path, target.path)
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.EEXIST) throw error
        copyExclusively(part = part, target = target)
    }
    true
} catch (error: ErrnoException) {
    if (error.errno == OsConstants.EEXIST) false else throw DownloadPublicationException(cause = error)
} catch (error: IOException) {
    throw DownloadPublicationException(cause = error)
}

private fun copyExclusively(part: PlatformFile, target: PlatformFile) {
    FileInputStream(part.path).use { input ->
        val flags = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL
        val fd = Os.open(target.path, flags, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        try {
            FileOutputStream(fd).use { input.copyTo(it) }
        } finally {
            // Even on failure only close our descriptor. The path may have been replaced.
            if (fd.valid()) Os.close(fd)
        }
    }
}

internal actual fun shareFileIdentity(part: PlatformFile, target: PlatformFile): Boolean {
    val source = Os.lstat(part.path)
    val destination = Os.lstat(target.path)
    return OsConstants.S_ISREG(source.st_mode) && OsConstants.S_ISREG(destination.st_mode) &&
            source.st_dev == destination.st_dev && source.st_ino == destination.st_ino
}
