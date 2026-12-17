package com.skyd.podaura.di

import com.skyd.podaura.api.model.repository.IArticleRepository
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.api.model.repository.IFeedGroupRepository
import com.skyd.podaura.model.repository.article.ArticleQueryRepository
import com.skyd.podaura.model.repository.download.DownloadQueueRepository
import com.skyd.podaura.model.repository.feed.FeedGroupRepository
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose

private val directLinkVerification = named("directLinkVerification")

/** Public host capabilities used by independently built features. */
internal val sharedApiModule = module {
    single<IFeedGroupRepository> {
        FeedGroupRepository(
            database = get(),
            reorder = get(),
            preferences = get(),
        )
    }
    single<IArticleRepository> { ArticleQueryRepository(get(), get()) }

    single(directLinkVerification) {
        HttpClient {
            followRedirects = false
            install(HttpTimeout) {
                requestTimeoutMillis = 10_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 10_000
            }
        }
    }.onClose { it?.close() }
    single<IDownloadQueueRepository> {
        DownloadQueueRepository(
            articleDao = get(),
            downloader = get(),
            directLinkClient = get(directLinkVerification),
        )
    }
}
