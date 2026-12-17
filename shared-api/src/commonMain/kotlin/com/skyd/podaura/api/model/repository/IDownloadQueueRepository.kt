package com.skyd.podaura.api.model.repository

import com.skyd.podaura.api.model.bean.download.DownloadArticle
import com.skyd.podaura.api.model.bean.download.DownloadArticleScope
import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.api.model.bean.download.DownloadTarget

interface IDownloadQueueRepository {
    suspend fun articlesByIds(articleIds: List<String>): List<DownloadArticle>

    /** Returns matching local articles in descending publication order, including articles without attachments. */
    suspend fun articlesInFeed(scope: DownloadArticleScope): List<DownloadArticle>

    /** Check whether a user-provided HTTP(S) link can be queued for guarded transfer. A network failure may throw. */
    suspend fun checkDirectLink(url: String): Boolean

    /** Submit validated targets. Repeating a submission returns its original receipt. */
    suspend fun submit(
        batchId: String,
        submissionId: String,
        targets: List<DownloadTarget>,
    ): DownloadReceipt

    suspend fun receipt(batchId: String, submissionId: String): DownloadReceipt?
}
