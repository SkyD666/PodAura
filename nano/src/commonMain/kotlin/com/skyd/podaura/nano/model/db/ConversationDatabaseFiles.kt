package com.skyd.podaura.nano.model.db

import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.isDirectory
import io.github.vinceglb.filekit.list
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.source
import io.github.vinceglb.filekit.withScopedAccess
import kotlinx.io.okio.asOkioSource
import okio.ByteString
import okio.FileSystem
import okio.HashingSource
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.Sink
import okio.Source
import okio.blackholeSink
import okio.buffer
import okio.use

/** Create exclusively and report the new file for cleanup before any writes. */
internal expect fun PlatformFile.createBackupSink(
    name: String,
    onCreated: (PlatformFile) -> Unit
): Sink

/** File identity independent of its path, or null if ownership cannot be checked. */
internal expect fun PlatformFile.backupFileKey(): Any?

/** Called with Room closed and the conversation lock held. */
internal class ConversationDatabaseFiles(
    path: String,
    private val files: FileSystem = FileSystem.SYSTEM,
) {
    private val database = path.toPath()
    private val parent = database.parent ?: ".".toPath()
    private val pending = "$path.move-pending".toPath()
    private val sidecars =
        listOf("$path-wal".toPath(), "$path-shm".toPath(), "$path-journal".toPath())
    private val members = sidecars + database

    private fun Source.digest() = HashingSource.sha256(this).use { source ->
        source.buffer().readAll(blackholeSink())
        source.hash
    }

    fun snapshot(): Map<String, ByteString>? = runCatching {
        // A failed metadata lookup must not silently omit a WAL.
        val names = files.list(parent).map { it.name }
        check(database.name in names && pending.name !in names)
        members.filter { it.name in names }.associate { path ->
            check(files.metadata(path).isRegularFile)
            path.name to files.source(path).digest()
        }
    }.getOrNull()

    suspend fun archiveIfUnchanged(
        directory: PlatformFile,
        expected: Map<String, ByteString>
    ): Boolean = directory.withScopedAccess {
        // Another instance may have changed the history while the picker was open.
        if (snapshot() != expected) return@withScopedAccess false
        check(directory.isDirectory())
        val names = directory.list().map { it.name.lowercase() }.toSet()
        check(members.none { it.name.lowercase() in names })

        // Document providers and other volumes cannot rename the originals atomically.
        val created = mutableMapOf<PlatformFile, Any?>()
        try {
            for (name in expected.keys) {
                val output = directory.createBackupSink(name) { created[it] = it.backupFileKey() }
                output.buffer().use { sink ->
                    files.source(parent / name).use { source -> sink.writeAll(source) }
                }
            }
            val copies = created.keys.associate { it.name to it.source().asOkioSource().digest() }
            check(copies == expected)
        } catch (failure: Exception) {
            for ([file, key] in created) {
                if (key != null && key == file.backupFileKey()) {
                    val _ = runCatching { file.delete(mustExist = false) }
                }
            }
            throw failure
        }

        // One rename commits the verified backup. An interrupted cleanup resumes before Room opens.
        files.atomicMove(source = database, target = pending)
        true
    }

    /** Finish committed moves and report whether Room will open an existing history. */
    fun prepareForOpen(): Boolean {
        val names = files.list(parent).map { it.name }
        if (pending.name !in names) {
            return database.name in names && files.metadata(database).size != 0L
        }
        check(database.name !in names && files.metadata(pending).isRegularFile)
        for (journal in sidecars) {
            if (journal.name in names) {
                check(files.metadata(journal).isRegularFile)
                files.delete(journal)
            }
        }
        files.delete(pending)
        return false
    }
}
