package com.skyd.podaura.model.bean.article

/** Keep the feed's enclosure order without retaining the article body after a refresh. */
data class NewArticle(
    val articleId: String,
    val feedUrl: String,
    val enclosures: List<EnclosureBean>,
)
