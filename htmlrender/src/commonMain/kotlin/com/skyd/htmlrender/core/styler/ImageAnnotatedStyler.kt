package com.skyd.htmlrender.core.styler

import androidx.compose.ui.text.AnnotatedString
import com.skyd.htmlrender.base.handler.ImageStyler

class ImageAnnotatedStyler(
    imageUrl: String,
    private val linkUrl: String?
) : IBeforeChildrenAnnotatedStyler, ImageStyler(imageUrl) {

    override fun beforeChildren(builder: AnnotatedString.Builder) {
        with(builder) {
            val start = length
            append(PLACE_HOLDER)
            addStringAnnotation(tag = TAG_NAME, annotation = imageUrl, start = start, end = length)
            if (linkUrl != null) {
                addStringAnnotation(
                    tag = LINK_TAG,
                    annotation = linkUrl,
                    start = start,
                    end = length
                )
            }
        }
    }

    companion object {
        const val TAG_NAME = "img"
        const val LINK_TAG = "img-href"
    }
}
