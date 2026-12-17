package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.model.repository.conversation.ConversationCapability
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

val feedManagementModule = module {
    includes(feedManagementRuntimeModule)
    val key = named(FeedManagementHistoryCodec.capabilityId)
    single<AssistantHistoryCodec>(key) { FeedManagementHistoryCodec }
    single<ConversationCapability>(key) { FeedManagementConversation { get() } }
}

internal expect val feedManagementRuntimeModule: Module
