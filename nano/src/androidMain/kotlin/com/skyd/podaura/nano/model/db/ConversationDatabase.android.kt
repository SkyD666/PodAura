package com.skyd.podaura.nano.model.db

import android.content.Context
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.fundation.di.get

actual fun conversationDatabasePath(): String =
    get<Context>().getDatabasePath(CONVERSATION_DATABASE_FILE_NAME).canonicalPath

actual fun ConversationDatabase.Companion.builder(path: String): RoomDatabase.Builder<ConversationDatabase> =
    Room.databaseBuilder<ConversationDatabase>(context = get<Context>(), name = path)
        // A full local playlist snapshot can exceed the framework driver's CursorWindow.
        .setDriver(BundledSQLiteDriver())
