package com.skyd.podaura.nano.model.db

import androidx.room3.Room
import androidx.room3.RoomDatabase
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.DB_DIR
import com.skyd.fundation.util.joinPath
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.Sink
import platform.posix.lstat
import platform.posix.stat

actual fun conversationDatabasePath(): String =
    joinPath(Const.DB_DIR, CONVERSATION_DATABASE_FILE_NAME)

actual fun ConversationDatabase.Companion.builder(path: String): RoomDatabase.Builder<ConversationDatabase> =
    Room.databaseBuilder<ConversationDatabase>(name = path).configureConversationDatabase()

internal actual fun PlatformFile.createBackupSink(
    name: String,
    onCreated: (PlatformFile) -> Unit
): Sink {
    val target = PlatformFile(this, name)
    val sink = FileSystem.SYSTEM.sink(file = target.path.toPath(), mustCreate = true)
    onCreated(target)
    return sink
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun PlatformFile.backupFileKey(): Any? = memScoped {
    val info = alloc<stat>()
    if (lstat(path, info.ptr) == 0) info.st_dev to info.st_ino else null
}
