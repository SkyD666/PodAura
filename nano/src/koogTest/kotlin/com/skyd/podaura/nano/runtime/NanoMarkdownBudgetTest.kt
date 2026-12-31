package com.skyd.podaura.nano.runtime

import com.skyd.podaura.nano.capabilities.articles.articleSearchHistory
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NanoMarkdownBudgetTest {
    @Test
    fun promptsKeepHistoryAt800AndSetIndependentTokenBudget() {
        val history = listOf(AssistantHistoryTurn(question = "old", reply = "h".repeat(800) + "EXCLUDED_TAIL"))
        val prompts = AssistantPrompts(
            request = AssistantTurnRequest(question = "new", history = history),
            catalog = CapabilityCatalog(emptyList()),
        )
        val snapshot = prompts.snapshot(final = true)
        assertFalse(nanoJson.encodeToString(snapshot).contains("EXCLUDED_TAIL"))
        assertTrue(nanoJson.encodeToString(snapshot).contains("h".repeat(800)))
        assertEquals(800, articleSearchHistory(history).single().reply.length)
        assertEquals(AssistantLimits.OUTPUT_TOKENS, snapshot.params.maxTokens)
        assertTrue(nanoJson.encodeToString(snapshot).contains("8000 characters including Markdown markers"))
    }

    @Test
    fun plainRepliesPreserveLiteralJsonLikeTextAndEnforce8000CharBoundary() = runTest {
        withContext(Dispatchers.Default) {
            for (raw in listOf(
                "[]",
                """{"text":"keep","kind":"note"}""",
                """{"outputs":1}""",
                "  {example",
                "[title](url)",
                "x".repeat(AssistantLimits.REPLY_CHARS),
            )) {
                val script = HttpScript(chatCompletion(raw))
                val events = KoogAssistantRuntime(capabilities = { emptyList() }, httpClient = script::client)
                    .run(request = AssistantTurnRequest("echo"), connection = testConnection())
                    .toList()
                assertEquals(AssistantRunEvent.Completed, events.last())
                assertEquals(
                    raw,
                    events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text },
                )
            }

            val overlong = "x".repeat(AssistantLimits.REPLY_CHARS + 1)
            val script = HttpScript(chatCompletion(overlong))
            val events = KoogAssistantRuntime(capabilities = { emptyList() }, httpClient = script::client)
                .run(request = AssistantTurnRequest("long"), connection = testConnection())
                .toList()
            assertEquals(
                AssistantLimits.REPLY_CHARS,
                events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text }.length,
            )
            assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), events.last())
        }
    }

    @Test
    fun openAiEndpointsReceiveTokenParameterAndTruncatedNonStreamReplyFails() = runTest {
        withContext(Dispatchers.Default) {
            val prompts = AssistantPrompts(request = AssistantTurnRequest("hello"), catalog = CapabilityCatalog(emptyList()))
            for (responses in listOf(false, true)) {
                val script = if (responses) {
                    HttpScript(responsesReply(responsesMessage("OK")))
                } else {
                    HttpScript(chatCompletion("OK"))
                }
                NanoTransport(
                    connection = if (responses) astra() else testConnection(),
                    baseClient = script.client(),
                ).use { transport ->
                    val executor = BudgetedExecutor(transport.executor)
                    executor.execute(prompt = prompts.snapshot(final = true), model = transport.model, tools = emptyList())
                }
                val field = if (responses) "max_output_tokens" else "max_completion_tokens"
                script.requests.forEach { assertEquals(16_384, it[field]?.jsonPrimitive?.int) }
            }
            val truncated = HttpScript(HttpReply(chatCompletion("partial").body.replace("\"finish_reason\":\"stop\"", "\"finish_reason\":\"length\"")))
            NanoTransport(connection = testConnection(), baseClient = truncated.client()).use { transport ->
                val failure = assertFailsWith<AssistantException> {
                    BudgetedExecutor(transport.executor).execute(
                        prompt = prompts.snapshot(final = true),
                        model = transport.model,
                        tools = emptyList(),
                    )
                }
                assertEquals(AssistantError.INVALID_OUTPUT, failure.error)
            }
        }
    }
}
