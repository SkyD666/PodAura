package com.skyd.podaura.nano.model.db

import android.content.Context
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import androidx.room3.Room
import androidx.room3.RoomDatabase
import com.skyd.fundation.di.get
import io.github.vinceglb.filekit.AndroidFile
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.name
import okio.Sink
import okio.sink

actual fun conversationDatabasePath(): String =
    get<Context>().getDatabasePath(CONVERSATION_DATABASE_FILE_NAME).canonicalPath

actual fun ConversationDatabase.Companion.builder(path: String): RoomDatabase.Builder<ConversationDatabase> =
    Room.databaseBuilder<ConversationDatabase>(context = get<Context>(), name = path)
        .configureConversationDatabase()

internal actual fun PlatformFile.createBackupSink(
    name: String,
    onCreated: (PlatformFile) -> Unit
): Sink {
    val tree = (androidFile as AndroidFile.UriWrapper).uri
    val parent =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val resolver = get<Context>().contentResolver
    val uri = checkNotNull(
        DocumentsContract.createDocument(
            resolver,
            parent,
            "application/octet-stream",
            name
        )
    )
    val target = PlatformFile(uri)
    onCreated(target)
    // A provider may resolve a conflict by assigning a different display name.
    check(target.name == name)
    return checkNotNull(resolver.openOutputStream(uri, "w")).sink()
}

internal actual fun PlatformFile.backupFileKey(): Any? = runCatching {
    val uri = (androidFile as AndroidFile.UriWrapper).uri
    get<Context>().contentResolver.openFileDescriptor(uri, "r")?.use {
        val info = Os.fstat(it.fileDescriptor)
        if (OsConstants.S_ISREG(info.st_mode)) info.st_dev to info.st_ino else null
    }
}.getOrNull()
