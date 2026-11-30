package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.model.repository.conversation.ConversationCapability
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

val playlistModule = module {
    includes(playlistRuntimeModule)
    val key = named(PlaylistHistoryCodec.capabilityId)
    single { PlaylistOperations(repository = get(), player = get()) }
    single<AssistantHistoryCodec>(key) { PlaylistHistoryCodec }
    single<AssistantCapabilityUi>(key) { PlaylistUi }
    single<ConversationCapability>(key) {
        PlaylistConversation(operations = get())
    }
}

internal expect val playlistRuntimeModule: Module
