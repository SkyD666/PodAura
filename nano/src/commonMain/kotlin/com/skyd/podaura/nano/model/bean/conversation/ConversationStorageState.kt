package com.skyd.podaura.nano.model.bean.conversation

enum class ConversationStorageState {
    LOADING, READY, SAVE_FAILED, OPEN_FAILED, OCCUPIED, NEWER_VERSION,
    BACKUP_AVAILABLE, BACKUP_FAILED
}

internal val ConversationStorageState.canBackUpAndStartOver: Boolean
    get() = this == ConversationStorageState.BACKUP_AVAILABLE ||
            this == ConversationStorageState.BACKUP_FAILED

class ConversationStorageException(val state: ConversationStorageState) : Exception(state.name)
