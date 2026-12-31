package com.skyd.podaura.nano.capabilities.articles.model.bean

import com.skyd.podaura.nano.capabilities.articles.model.ArticleHistoryCodec
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.core.UnreadableContent
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArticleSearchContentTest {
    @Test
    fun validatedCardsRoundTripThroughCapabilityHistoryWithoutUnverifiedProse() {
        val answer = ValidatedAssistantAnswer(AssistantAnswerKind.RESULTS, "", listOf(card("local-id")))
        val content = ArticleSearchContent.recommendations(answer)
        val snapshot = content.historySnapshot()!!
        assertEquals("articles", snapshot.capabilityId)
        assertEquals("RESULTS", snapshot.summary)
        assertEquals(answer.articles, ArticleSearchContent.historyArticles(snapshot))
        assertNull(ArticleSearchContent.unranked(listOf(card("candidate").article)).historySnapshot())
        assertTrue(ArticleSearchContent.historyArticles(snapshot.copy(capabilityId = "episodes")).isEmpty())
        assertTrue(ArticleSearchContent.historyArticles(AssistantHistorySnapshot("articles", "", "invalid")).isEmpty())
    }

    @Test
    fun storedArticlesSurviveRetiredEpisodeFieldsAndLegacyReferenceEnvelopes() {
        val articles = """[{"article":{"articleId":"a","title":"Episode 12","sourceName":"Feed","snippet":"","episodeNumber":12},"reason":"Reason"}]"""
        val recommendations = CapabilityRecord(
            capabilityId = "articles",
            version = 1,
            payload = """{"kind":"RESULTS","articles":$articles}""",
            fallback = "",
        )
        val decoded = assertIs<ArticleSearchContent>(ArticleHistoryCodec.decodeContent(recommendations))
        assertEquals("Episode 12", decoded.answer?.articles?.single()?.article?.title)

        // Legacy beta rows stored a retired "reference" field on AssistantReplyContent Aggregate.
        val codec = ConversationRecordCodec(listOf(ArticleHistoryCodec))
        val legacyAggregate = """{"capabilityId":"assistant","version":1,"payload":"{\"kind\":\"CLARIFICATION\",\"text\":\"Which one?\",\"parts\":[],\"reference\":\"{\\\"capabilityId\\\":\\\"articles\\\",\\\"version\\\":2,\\\"payload\\\":\\\"{}\\\",\\\"fallback\\\":\\\"\\\"}\"}","fallback":"Which one?"}"""
        val reply = assertIs<AssistantReplyContent>(codec.content(legacyAggregate))
        assertEquals("Which one?", reply.text)
        assertTrue(reply.parts.isEmpty())

        // Standalone retired version=2 records degrade safely to UnreadableContent instead of crashing.
        val retiredTopLevel = """{"capabilityId":"articles","version":2,"payload":"{}","fallback":""}"""
        assertIs<UnreadableContent>(codec.content(retiredTopLevel))
    }

    @Test
    fun oversizedCardsAreDroppedWholeAndRemainingIdsArePreserved() {
        val content = ArticleSearchContent.recommendations(ValidatedAssistantAnswer(
            AssistantAnswerKind.RESULTS, "", listOf(card("keep-id"), card("large-id", "喵".repeat(800_000))),
        ))
        assertTrue(content.retainedBytes <= AssistantLimits.CONTENT_BYTES)
        assertEquals(listOf("keep-id"), content.answer!!.articles.map { it.article.articleId })
        assertTrue(content.answer.resultsChanged)
        val candidates = ArticleSearchContent.unranked(listOf(card("keep-id").article, card("large-id", "x".repeat(AssistantLimits.TURN_BYTES)).article))
        assertEquals(listOf("keep-id"), candidates.candidates.map { it.articleId })
        assertTrue(candidates.retainedBytes <= AssistantLimits.CONTENT_BYTES)
    }

    @Test
    fun noMatchOutcomeAndCandidateFlagRemainCapabilityOwned() {
        val content = ArticleSearchContent.recommendations(ValidatedAssistantAnswer(
            AssistantAnswerKind.NO_MATCH, "", emptyList(), hadCandidates = true,
        ))
        assertEquals("NO_MATCH", content.historySnapshot()!!.summary)
        assertTrue(content.answer!!.hadCandidates)
        assertTrue(ArticleSearchContent.historyArticles(content.historySnapshot()).isEmpty())
    }

    private fun card(id: String, title: String = "Local article") = RecommendedArticle(
        AssistantArticle(id, title, "Source", snippet = "Local snippet"), "Reason",
    )
}
