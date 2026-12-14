package com.skyd.podaura.nano.model.db

import androidx.room3.Room
import androidx.room3.RoomDatabase
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.DB_DIR
import io.github.vinceglb.filekit.PlatformFile
import okio.Sink
import okio.sink
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

actual fun conversationDatabasePath(): String =
    File(Const.DB_DIR, CONVERSATION_DATABASE_FILE_NAME).canonicalPath

actual fun ConversationDatabase.Companion.builder(path: String): RoomDatabase.Builder<ConversationDatabase> =
    Room.databaseBuilder<ConversationDatabase>(name = path).configureConversationDatabase()

internal actual fun PlatformFile.createBackupSink(
    name: String,
    onCreated: (PlatformFile) -> Unit
): Sink {
    val target = PlatformFile(this, name)
    val stream = Files.newOutputStream(target.file.toPath(), StandardOpenOption.CREATE_NEW)
    onCreated(target)
    return stream.sink()
}

internal actual fun PlatformFile.backupFileKey(): Any? = runCatching {
    Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        .fileKey()
}.getOrNull()
