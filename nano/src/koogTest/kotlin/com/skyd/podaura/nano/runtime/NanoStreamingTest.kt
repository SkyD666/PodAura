package com.skyd.podaura.nano.runtime

import ai.koog.prompt.streaming.StreamFrame
import com.skyd.podaura.nano.capabilities.articles.RecordingCatalog
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NanoStreamingTest {
    @Test
    fun emitsOnlyTextDeltasAndRequiresCompleteAndNormalEnd() = runTest {
        val deltas = mutableListOf<String>()
        collectReply(
            flowOf(
                StreamFrame.ReasoningDelta(text = "hidden"),
                StreamFrame.TextDelta("one "),
                StreamFrame.TextDelta("two"),
                StreamFrame.TextComplete("one two"),
                StreamFrame.End("stop"),
            )
        ) { deltas += it }
        assertEquals(listOf("one ", "two"), deltas)
        val valid = listOf(
            StreamFrame.TextDelta("text"),
            StreamFrame.TextComplete("text"),
            StreamFrame.End("stop"),
        )
        val invalid = listOf(
            valid.dropLast(1),
            valid + StreamFrame.End("stop"),
            listOf(StreamFrame.TextComplete("text"), StreamFrame.End("stop")),
            valid.dropLast(1) + StreamFrame.End("length"),
            valid.dropLast(1) + StreamFrame.End(null),
            listOf(valid[0], valid[1], valid[1], valid[2]),
            listOf(valid[0], StreamFrame.TextComplete("other"), valid[2]),
            valid + StreamFrame.TextDelta("late"),
        )
        invalid.forEach { frames ->
            val failure = assertFailsWith<AssistantException> {
                collectReply(flowOf(*frames.toTypedArray())) {}
            }
            assertEquals(AssistantError.STREAM_INTERRUPTED, failure.error)
        }
    }

    @Test
    fun overlongTextRetainsTheBoundedPrefixAndSignalsInterruption() = runTest {
        var text = ""
        assertFailsWith<AssistantException> {
            collectReply(flowOf(StreamFrame.TextDelta("x".repeat(AssistantLimits.REPLY_CHARS + 1)))) {
                text += it
            }
        }
        assertEquals(8_000, text.length)
    }

    @Test
    fun exactMarkdownBoundaryCompletesAndMarkersCountTowardsLimit() = runTest {
        val markdown = "**" + "喵".repeat(7_996) + "**"
        var received = ""
        collectReply(
            flowOf(
                StreamFrame.TextDelta(markdown),
                StreamFrame.TextComplete(markdown),
                StreamFrame.End("stop"),
            )
        ) { received += it }
        assertEquals(markdown, received)
        assertEquals(8_000, received.length)
    }

    @Test
    fun firstTextAndIdleTimeoutsAreFailuresWhileUserCancellationPropagates() = runTest {
        var failure: AssistantFailure? = null
        val stalled = launch {
            try {
                collectReply(
                    flow {
                        emit(StreamFrame.ReasoningDelta(text = "hidden"))
                        awaitCancellation()
                    }
                ) {}
            } catch (error: AssistantException) {
                failure = error.error
            }
        }
        advanceTimeBy(15_001)
        runCurrent()
        stalled.join()
        assertEquals(AssistantError.STREAM_INTERRUPTED, failure)

        var cancellation = false
        var converted = false
        val stopped = launch {
            try {
                collectReply(
                    flow {
                        emit(StreamFrame.TextDelta("partial"))
                        awaitCancellation()
                    }
                ) {}
            } catch (_: CancellationException) {
                cancellation = true
            } catch (_: AssistantException) {
                converted = true
            }
        }
        runCurrent()
        stopped.cancelAndJoin()
        assertTrue(cancellation)
        assertFalse(converted)
    }

    @Test
    fun streamingReplyParserStreamsPlainTextAndJsonTextWithoutLeakingJsonSyntax() = runTest {
        val plainChunks = mutableListOf<String>()
        val plainParser = StreamingReplyParser { plainChunks += it }
        listOf("  ", "Hello ", "world!").forEach { plainParser.feed(it) }
        assertEquals(listOf("  Hello ", "world!"), plainChunks)
        assertEquals("  Hello world!", plainParser.emittedText)

        // Feed JSON with escapes, surrogate pair split across chunks, and nested "text" key.
        val json = """{"kind":"RESULTS","text":"你好\n\"世界\"\uD83D\uDE00","outputs":{"articles":{"items":[{"id":"1","text":"nested"}]}}}"""
        val jsonChunks = mutableListOf<String>()
        val jsonParser = StreamingReplyParser { jsonChunks += it }
        json.chunked(3).forEach { jsonParser.feed(it) }
        assertTrue(jsonChunks.size > 1)
        assertEquals("你好\n\"世界\"\uD83D\uDE00", jsonChunks.joinToString(""))
        assertEquals("你好\n\"世界\"\uD83D\uDE00", jsonParser.emittedText)
        assertFalse(jsonChunks.any { "{" in it || "nested" in it || "RESULTS" in it })

        // Reordered keys where outputs comes before text.
        val reordered = """{"outputs":{"articles":{"items":[]}},"kind":"NO_MATCH","text":"没有找到匹配项"}"""
        val reorderedChunks = mutableListOf<String>()
        val reorderedParser = StreamingReplyParser { reorderedChunks += it }
        reordered.chunked(4).forEach { reorderedParser.feed(it) }
        assertEquals("没有找到匹配项", reorderedChunks.joinToString(""))

        // Empty text in JSON produces zero deltas.
        val emptyTextChunks = mutableListOf<String>()
        val emptyTextParser = StreamingReplyParser { emptyTextChunks += it }
        emptyTextParser.feed("""{"kind":"RESULTS","text":"","outputs":{}}""")
        assertTrue(emptyTextChunks.isEmpty())

        // Non-JSON text starting with '{' emits nothing during JSON scan so modelReply falls back cleanly.
        val braceChunks = mutableListOf<String>()
        val braceParser = StreamingReplyParser { braceChunks += it }
        braceParser.feed("{note} hello")
        assertTrue(braceChunks.isEmpty())
    }

    @Test
    fun runtimeStreamsMultiChunkPlainAndJsonCardRepliesAcrossAllProtocols() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()

            // 1. OpenAI Chat Completions: tool call + multi-chunk JSON card reply streams text before ContentReady.
            val cardJson = """{"kind":"RESULTS","text":"为你找到 1 篇 Kotlin 播客。","outputs":{"articles":{"articles":[{"articleId":"a","reason":"Matched"}]}}}"""
            val jsonChunks = cardJson.chunked(12).map { chatStreamChunk(content = it) } +
                    listOf(chatStreamChunk(finishReason = "stop"), "[DONE]")
            val openAiScript = HttpScript(
                chatToolCalls("search_articles", "call-1" to """{"keywords":["kotlin"]}"""),
                sseReply(*jsonChunks.toTypedArray()),
            )
            val openAiRuntime = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = openAiScript::client,
            )
            val openAiEvents = openAiRuntime.run(
                request = AssistantTurnRequest("找 Kotlin 播客"),
                connection = testConnection(),
            ).toList()
            val openAiDeltas = openAiEvents.filterIsInstance<AssistantRunEvent.ReplyDelta>()
            assertTrue(openAiDeltas.size >= 2, "Expected multi-chunk ReplyDelta, got $openAiDeltas")
            assertEquals("为你找到 1 篇 Kotlin 播客。", openAiDeltas.joinToString("") { it.text })
            val firstDeltaIndex = openAiEvents.indexOfFirst { it is AssistantRunEvent.ReplyDelta }
            val contentIndex = openAiEvents.indexOfFirst { it is AssistantRunEvent.ContentReady }
            assertTrue(firstDeltaIndex in 0 until contentIndex, "Expected text to stream before ContentReady")
            assertIs<ArticleSearchContent>((openAiEvents[contentIndex] as AssistantRunEvent.ContentReady).content)
            assertEquals(AssistantRunEvent.Completed, openAiEvents.last())

            // 2. OpenAI Responses: multi-chunk plain text reply.
            val responsesScript = HttpScript(
                sseReply(
                    """{"type":"response.output_text.delta","sequence_number":0,"item_id":"m1","output_index":0,"content_index":0,"delta":"Hello "}""",
                    """{"type":"response.output_text.delta","sequence_number":1,"item_id":"m1","output_index":0,"content_index":0,"delta":"Responses!"}""",
                    """{"type":"response.completed","sequence_number":2,"response":${responsesObject(responsesMessage("Hello Responses!"))}}""",
                )
            )
            val responsesEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = responsesScript::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = astra()).toList()
            assertEquals(
                listOf("Hello ", "Responses!"),
                responsesEvents.filterIsInstance<AssistantRunEvent.ReplyDelta>().map { it.text },
            )
            assertEquals(AssistantRunEvent.Completed, responsesEvents.last())

            // 3. Anthropic Messages: multi-chunk plain text reply.
            val claudeSse = sseReply(
                """{"type":"message_start","message":{"id":"m1","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello "}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Claude!"}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":2}}""",
                """{"type":"message_stop"}""",
            )
            val claudeScript = NativeScript(
                protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
                replies = listOf(claudeSse),
            )
            val claudeEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = claudeScript::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = claudeScript.connection).toList()
            assertEquals(
                listOf("Hello ", "Claude!"),
                claudeEvents.filterIsInstance<AssistantRunEvent.ReplyDelta>().map { it.text },
            )
            assertEquals(AssistantRunEvent.Completed, claudeEvents.last())

            // 4. Gemini GenerateContent: multi-chunk plain text reply.
            val geminiSse = sseReply(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"Hello "}]},"index":0}]}""",
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"Gemini!"}]},"finishReason":"STOP","index":0}]}""",
            )
            val geminiScript = NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(geminiSse),
            )
            val geminiEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = geminiScript::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = geminiScript.connection).toList()
            assertEquals(
                listOf("Hello ", "Gemini!"),
                geminiEvents.filterIsInstance<AssistantRunEvent.ReplyDelta>().map { it.text },
            )
            assertEquals(AssistantRunEvent.Completed, geminiEvents.last())
        }
    }

    @Test
    fun commentaryBeforeToolCallAndInvalidJsonCardOutputResetCleanlyWhileDisconnectPreservesPartial() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()
            // 1. Commentary emitted before tool_calls triggers ReplyReset, never leaking into final reply.
            val commentaryAndTool = sseReply(
                chatStreamChunk(content = "Let me check..."),
                buildJsonObject {
                    put("id", "test")
                    put("object", "chat.completion.chunk")
                    put("created", 0)
                    put("model", "user-model")
                    put("choices", buildJsonArray {
                        add(buildJsonObject {
                            put("index", 0)
                            put("delta", buildJsonObject {
                                put("tool_calls", buildJsonArray {
                                    add(buildJsonObject {
                                        put("index", 0)
                                        put("id", "c1")
                                        put("type", "function")
                                        put("function", buildJsonObject {
                                            put("name", "search_articles")
                                            put("arguments", "{}")
                                        })
                                    })
                                })
                            })
                        })
                    })
                }.toString(),
                chatStreamChunk(finishReason = "tool_calls"),
                "[DONE]",
            )
            val commentaryScript = HttpScript(
                commentaryAndTool,
                sseReply(
                    chatStreamChunk(content = "Final "),
                    chatStreamChunk(content = "answer."),
                    chatStreamChunk(finishReason = "stop"),
                    "[DONE]",
                ),
            )
            val commentaryEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = commentaryScript::client,
            ).run(request = AssistantTurnRequest("Check"), connection = testConnection()).toList()
            assertTrue(AssistantRunEvent.ReplyReset in commentaryEvents)
            val afterReset = commentaryEvents.drop(commentaryEvents.lastIndexOf(AssistantRunEvent.ReplyReset) + 1)
            assertEquals(
                listOf("Final ", "answer."),
                afterReset.filterIsInstance<AssistantRunEvent.ReplyDelta>().map { it.text },
            )
            assertEquals(AssistantRunEvent.Completed, commentaryEvents.last())

            // 2. Mid-stream disconnect (missing [DONE]) preserves partial ReplyDelta and fails with STREAM_INTERRUPTED.
            for (brokenStream in listOf(
                sseReply(chatStreamChunk(content = "Partial reply")),
                sseReply(chatStreamChunk(content = "Partial reply"), chatStreamChunk(finishReason = "stop")),
            )) {
                val brokenScript = HttpScript(brokenStream)
                val brokenEvents = KoogAssistantRuntime(
                    capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                    httpClient = brokenScript::client,
                ).run(request = AssistantTurnRequest("Hi"), connection = testConnection()).toList()
                assertEquals(
                    listOf("Partial reply"),
                    brokenEvents.filterIsInstance<AssistantRunEvent.ReplyDelta>().map { it.text },
                )
                assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), brokenEvents.last())
            }

            // 3. Invalid JSON card streams its "text", then triggers ReplyReset and repairs cleanly.
            val badCard = """{"kind":"RESULTS","text":"Bad card","outputs":{"articles":{"articles":[{"articleId":"missing","reason":"Wrong"}]}}}"""
            val goodCard = """{"kind":"RESULTS","text":"Fixed card","outputs":{"articles":{"articles":[{"articleId":"a","reason":"Matched"}]}}}"""
            val repairCardScript = HttpScript(
                chatToolCalls("search_articles", "c1" to "{}"),
                sseReply(chatStreamChunk(content = badCard), chatStreamChunk(finishReason = "stop"), "[DONE]"),
                sseReply(chatStreamChunk(content = goodCard), chatStreamChunk(finishReason = "stop"), "[DONE]"),
            )
            val repairCardEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = repairCardScript::client,
            ).run(request = AssistantTurnRequest("Find"), connection = testConnection()).toList()
            assertTrue(AssistantRunEvent.ReplyReset in repairCardEvents)
            assertEquals("Fixed card", replayVisibleText(repairCardEvents))
            assertEquals(AssistantRunEvent.Completed, repairCardEvents.last())

            // 4. Mid-stream corrupt SSE JSON after emitting ReplyDelta fails STREAM_INTERRUPTED without silent retry.
            val corruptAfterDelta = HttpScript(
                sseReply(chatStreamChunk(content = "Hello "), "{corrupt-json"),
                sseReply(chatStreamChunk(content = "Should not run"), chatStreamChunk(finishReason = "stop"), "[DONE]"),
            )
            val corruptEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = corruptAfterDelta::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = testConnection()).toList()
            assertEquals(1, corruptAfterDelta.requests.size)
            assertEquals("Hello ", replayVisibleText(corruptEvents))
            assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), corruptEvents.last())

            // 5. Whitespace-only JSON card text reconciles to blank before ContentReady.
            val blankCard = """{"kind":"RESULTS","text":"   ","outputs":{"articles":{"articles":[{"articleId":"a","reason":"Matched"}]}}}"""
            val blankCardScript = HttpScript(
                chatToolCalls("search_articles", "c1" to "{}"),
                sseReply(chatStreamChunk(content = blankCard), chatStreamChunk(finishReason = "stop"), "[DONE]"),
            )
            val blankCardEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = blankCardScript::client,
            ).run(request = AssistantTurnRequest("Show card"), connection = testConnection()).toList()
            assertEquals("", replayVisibleText(blankCardEvents))
            val resetIdx = blankCardEvents.lastIndexOf(AssistantRunEvent.ReplyReset)
            val readyIdx = blankCardEvents.indexOfFirst { it is AssistantRunEvent.ContentReady }
            assertTrue(resetIdx in 0 until readyIdx)
            assertEquals(AssistantRunEvent.Completed, blankCardEvents.last())
        }
    }

    @Test
    fun truncationRepairAndPartialPreservationWorkAcrossAllFourProtocols() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()

            // 1. Anthropic max_tokens repairs in useTools with ReplyReset.
            val claudeTruncated = sseReply(
                """{"type":"message_start","message":{"id":"m1","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Cut off"}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"message_delta","delta":{"stop_reason":"max_tokens"},"usage":{"output_tokens":2}}""",
                """{"type":"message_stop"}""",
            )
            val claudeComplete = sseReply(
                """{"type":"message_start","message":{"id":"m2","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Repaired Claude"}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":2}}""",
                """{"type":"message_stop"}""",
            )
            val claudeRepairScript = NativeScript(
                protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
                replies = listOf(claudeTruncated, claudeComplete),
            )
            val claudeRepairEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = claudeRepairScript::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = claudeRepairScript.connection).toList()
            assertEquals(2, claudeRepairScript.requests.size)
            assertTrue(AssistantRunEvent.ReplyReset in claudeRepairEvents)
            assertEquals("Repaired Claude", replayVisibleText(claudeRepairEvents))
            assertEquals(AssistantRunEvent.Completed, claudeRepairEvents.last())

            // 2. Gemini MAX_TOKENS repairs in useTools with ReplyReset.
            val geminiTruncated = sseReply(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"Cut "}]}}]}""",
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"off"}]},"finishReason":"MAX_TOKENS"}]}""",
            )
            val geminiComplete = sseReply(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"Repaired Gemini"}]},"finishReason":"STOP"}]}""",
            )
            val geminiRepairScript = NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(geminiTruncated, geminiComplete),
            )
            val geminiRepairEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = geminiRepairScript::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = geminiRepairScript.connection).toList()
            assertEquals(2, geminiRepairScript.requests.size)
            assertTrue(AssistantRunEvent.ReplyReset in geminiRepairEvents)
            assertEquals("Repaired Gemini", replayVisibleText(geminiRepairEvents))
            assertEquals(AssistantRunEvent.Completed, geminiRepairEvents.last())

            // 3. Responses response.incomplete repairs after streaming partial text AND when JSON breaks before "text".
            val responsesIncomplete = sseReply(
                """{"type":"response.output_text.delta","sequence_number":0,"item_id":"m1","output_index":0,"content_index":0,"delta":"Partial resp"}""",
                """{"type":"response.incomplete","sequence_number":1,"response":${responsesObject(status = "incomplete")}}""",
            )
            val responsesJsonPrefixIncomplete = sseReply(
                """{"type":"response.output_text.delta","sequence_number":0,"item_id":"m1","output_index":0,"content_index":0,"delta":"{\"kind\":\"RES"}""",
                """{"type":"response.incomplete","sequence_number":1,"response":${responsesObject(status = "incomplete")}}""",
            )
            val responsesComplete = sseReply(
                """{"type":"response.output_text.delta","sequence_number":0,"item_id":"m2","output_index":0,"content_index":0,"delta":"Repaired Responses"}""",
                """{"type":"response.completed","sequence_number":1,"response":${responsesObject(responsesMessage("Repaired Responses"))}}""",
            )
            for (first in listOf(responsesIncomplete, responsesJsonPrefixIncomplete)) {
                val script = HttpScript(first, responsesComplete)
                val events = KoogAssistantRuntime(
                    capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                    httpClient = script::client,
                ).run(request = AssistantTurnRequest("Hi"), connection = astra()).toList()
                assertEquals(2, script.requests.size)
                assertEquals("Repaired Responses", replayVisibleText(events))
                assertEquals(AssistantRunEvent.Completed, events.last())
            }

            // 4. buildReply catches INVALID_OUTPUT from truncation on attempt == 0 and repairs on attempt == 1.
            // Use 1 tool call (with 8 total budget: 1 tool call + 5 bad/empty -> break to buildReply, or 6 calls in one turn).
            val buildReplyTruncated = HttpScript(
                chatToolCalls(
                    "search_articles",
                    *(1..AssistantLimits.MODEL_CALLS).map { "c$it" to "{}" }.toTypedArray(),
                ),
                sseReply(chatStreamChunk(content = "Half"), chatStreamChunk(finishReason = "length"), "[DONE]"),
                sseReply(chatStreamChunk(content = "Complete"), chatStreamChunk(finishReason = "stop"), "[DONE]"),
            )
            val buildReplyEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = buildReplyTruncated::client,
            ).run(request = AssistantTurnRequest("Search"), connection = testConnection()).toList()
            assertEquals(3, buildReplyTruncated.requests.size)
            assertTrue(AssistantRunEvent.ReplyReset in buildReplyEvents)
            assertEquals("Complete", replayVisibleText(buildReplyEvents))
            assertEquals(AssistantRunEvent.Completed, buildReplyEvents.last())

            // 5. Non-repairable truncation on final buildReply attempt preserves partial text + STREAM_INTERRUPTED.
            val finalTruncated = HttpScript(
                chatToolCalls(
                    "search_articles",
                    *(1..AssistantLimits.MODEL_CALLS).map { "c$it" to "{}" }.toTypedArray(),
                ),
                sseReply(chatStreamChunk(content = "First cut"), chatStreamChunk(finishReason = "length"), "[DONE]"),
                sseReply(chatStreamChunk(content = "Kept partial"), chatStreamChunk(finishReason = "length"), "[DONE]"),
            )
            val finalTruncatedEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = finalTruncated::client,
            ).run(request = AssistantTurnRequest("Search"), connection = testConnection()).toList()
            assertEquals("Kept partial", replayVisibleText(finalTruncatedEvents))
            assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), finalTruncatedEvents.last())
        }
    }

    @Test
    fun midStreamDisconnectPreservesBufferedDeltasOnNativeAndResponsesProtocols() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()

            // 1. Responses missing response.completed preserves partial text.
            val respBroken = HttpScript(
                sseReply(
                    """{"type":"response.output_text.delta","sequence_number":0,"item_id":"m1","output_index":0,"content_index":0,"delta":"Resp partial"}""",
                )
            )
            val respEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = respBroken::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = astra()).toList()
            assertEquals("Resp partial", replayVisibleText(respEvents))
            assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), respEvents.last())

            // 2. Anthropic missing message_stop preserves partial text.
            val claudeBroken = NativeScript(
                protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
                replies = listOf(
                    sseReply(
                        """{"type":"message_start","message":{"id":"m1","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
                        """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                        """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Claude partial"}}""",
                        """{"type":"content_block_stop","index":0}""",
                        """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":2}}""",
                    )
                ),
            )
            val claudeEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = claudeBroken::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = claudeBroken.connection).toList()
            assertEquals("Claude partial", replayVisibleText(claudeEvents))
            assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), claudeEvents.last())

            // 3. Gemini missing STOP preserves partial text.
            val geminiBroken = NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(
                    sseReply(
                        """{"candidates":[{"content":{"role":"model","parts":[{"text":"Gemini partial"}]},"finishReason":null}]}""",
                    )
                ),
            )
            val geminiEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = geminiBroken::client,
            ).run(request = AssistantTurnRequest("Hi"), connection = geminiBroken.connection).toList()
            assertEquals("Gemini partial", replayVisibleText(geminiEvents))
            assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), geminiEvents.last())
        }
    }

    @Test
    fun nativeMultiChunkThinkingNullFieldsAndSyntheticGeminiIdsWorkInStreaming() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()

            // 1. Anthropic: [thinking(0) with null signature, redacted_thinking(1), thinking(2), tool_use(3) with split partial_json & null input].
            val claudeMultiBlock = sseReply(
                """{"type":"message_start","message":{"id":"m1","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":null,"signature":null}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"plan 1"}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig-"}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"1"}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"opaque-1"}}""",
                """{"type":"content_block_stop","index":1}""",
                """{"type":"content_block_start","index":2,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
                """{"type":"content_block_delta","index":2,"delta":{"type":"thinking_delta","thinking":"plan 2"}}""",
                """{"type":"content_block_delta","index":2,"delta":{"type":"signature_delta","signature":"sig-2"}}""",
                """{"type":"content_block_stop","index":2}""",
                """{"type":"content_block_start","index":3,"content_block":{"type":"tool_use","id":"call-1","name":"search_articles","input":null}}""",
                """{"type":"content_block_delta","index":3,"delta":{"type":"input_json_delta","partial_json":"{\"keywords\":"}}""",
                """{"type":"content_block_delta","index":3,"delta":{"type":"input_json_delta","partial_json":"[\"kotlin\"]}"}}""",
                """{"type":"content_block_stop","index":3}""",
                """{"type":"message_delta","delta":{"stop_reason":null},"usage":{"output_tokens":5}}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":10}}""",
                """{"type":"message_stop"}""",
            )
            val claudeFinal = sseReply(
                """{"type":"message_start","message":{"id":"m2","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":null}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Part 1 "}}""",
                """{"type":"content_block_stop","index":0}""",
                """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Part 2"}}""",
                """{"type":"content_block_stop","index":1}""",
                """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":4}}""",
                """{"type":"message_stop"}""",
            )
            val claudeScript = NativeScript(
                protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
                replies = listOf(claudeMultiBlock, claudeFinal),
            )
            val claudeEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = claudeScript::client,
            ).run(request = AssistantTurnRequest("Search"), connection = claudeScript.connection).toList()
            assertEquals(AssistantRunEvent.Completed, claudeEvents.last())
            assertEquals("Part 1 Part 2", replayVisibleText(claudeEvents))
            val replayedAssistant = (claudeScript.requests[1]["messages"] as JsonArray)
                .map { it.jsonObject }
                .first { it["role"] == JsonPrimitive("assistant") }
            val replayedContent = replayedAssistant["content"] as JsonArray
            assertEquals(4, replayedContent.size)
            assertEquals(JsonPrimitive("sig-1"), replayedContent[0].jsonObject["signature"])
            assertEquals(JsonPrimitive("opaque-1"), replayedContent[1].jsonObject["data"])
            assertEquals(JsonPrimitive("sig-2"), replayedContent[2].jsonObject["signature"])

            // 2. Gemini: explicit nulls, [thought, text] -> [text], and streaming tool call with null id + replay.
            val geminiCallNoId = sseReply(
                """{"error":null,"promptFeedback":{"blockReason":null},"candidates":[{"content":{"role":"model","parts":[{"text":"thinking...","thought":true,"thoughtSignature":"ts-1"}]},"finishReason":null}]}""",
                """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":null,"name":"search_articles","args":{}},"thoughtSignature":"ts-2"}]},"finishReason":"STOP"}]}""",
            )
            val geminiThoughtThenText = sseReply(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"hmm","thought":true,"thoughtSignature":"ts-3"},{"text":"Hello "}]},"finishReason":null}]}""",
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"Gemini!"}]},"finishReason":"STOP"}]}""",
            )
            val geminiScript = NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(geminiCallNoId, geminiThoughtThenText),
            )
            val geminiEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = geminiScript::client,
            ).run(request = AssistantTurnRequest("Search"), connection = geminiScript.connection).toList()
            assertEquals(AssistantRunEvent.Completed, geminiEvents.last())
            assertEquals("Hello Gemini!", replayVisibleText(geminiEvents))
            val geminiSecondContents = geminiScript.requests[1]["contents"] as JsonArray
            assertFalse(geminiSecondContents.last().toString().contains("\"id\""))
            assertTrue(geminiSecondContents.toString().contains("ts-2"))
        }
    }

    @Test
    fun responsesCommentaryDoesNotLeakIntoFinalJsonCardAndSupportsMultipleToolSegments() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()

            // 1. commentary + final_answer JSON card (no tool calls) does not leak or corrupt JSON.
            val cardJson = """{"kind":"RESULTS","text":"Card answer","outputs":{"articles":{"articles":[{"articleId":"a","reason":"Matched"}]}}}"""
            val commentaryThenCard = sseReply(
                """{"type":"response.output_item.added","sequence_number":0,"output_index":0,"item":{"id":"m0","type":"message","role":"assistant","phase":"commentary","status":"in_progress","content":[]}}""",
                """{"type":"response.output_text.delta","sequence_number":1,"item_id":"m0","output_index":0,"content_index":0,"delta":"Thinking aloud..."}""",
                """{"type":"response.output_item.added","sequence_number":2,"output_index":1,"item":{"id":"m1","type":"message","role":"assistant","phase":"final_answer","status":"in_progress","content":[]}}""",
                """{"type":"response.output_text.delta","sequence_number":3,"item_id":"m1","output_index":1,"content_index":0,"delta":${nanoJson.encodeToString(cardJson)}}""",
                """{"type":"response.completed","sequence_number":4,"response":${responsesObject(responsesMessage("Thinking aloud...", phase = "commentary"), responsesMessage(cardJson, phase = "final_answer"))}}""",
            )
            val cardScript = HttpScript(
                responsesReply(responsesCall("s1", "{}", "search_articles")),
                commentaryThenCard,
            )
            val cardEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = cardScript::client,
            ).run(request = AssistantTurnRequest("Find"), connection = astra()).toList()
            assertEquals("Card answer", replayVisibleText(cardEvents))
            assertFalse(cardEvents.any { it is AssistantRunEvent.ReplyDelta && "Thinking aloud" in it.text })
            assertTrue(cardEvents.any { it is AssistantRunEvent.ContentReady && it.content is ArticleSearchContent })
            assertEquals(AssistantRunEvent.Completed, cardEvents.last())

            // 2. Multi-segment commentary1 -> tool1 -> commentary2 -> tool2 replays cleanly in exact order.
            val c1 = responsesMessage("Step 1", phase = "commentary")
            val t1 = responsesCall("s1", "{}", "search_articles")
            val c2 = JsonObject(responsesMessage("Step 2", phase = "commentary") + ("id" to JsonPrimitive("msg-test-2")))
            val t2 = responsesCall("s2", "{}", "search_articles")
            val multiScript = HttpScript(
                responsesReply(c1, t1, c2, t2),
                responsesReply(responsesMessage("All done.")),
            )
            val multiEvents = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = multiScript::client,
            ).run(request = AssistantTurnRequest("Find twice"), connection = astra()).toList()
            assertEquals("All done.", replayVisibleText(multiEvents))
            assertEquals(AssistantRunEvent.Completed, multiEvents.last())
            val replayedInput = multiScript.requests[1]["input"]!!.jsonArray
            assertTrue(c1 in replayedInput && t1 in replayedInput && c2 in replayedInput && t2 in replayedInput)
        }
    }

    @Test
    fun hunyuanPreservedThinkingReplaysVerbatimAcrossToolCallsAndHandlesEmptyArgumentsAndUsageChunks() = runTest {
        withContext(Dispatchers.Default) {
            val catalog = RecordingCatalog()
            val hunyuan = AssistantConnection(
                baseUrl = "https://tokenhub.tencentmaas.com/v1/",
                modelId = "hy4-flash",
                apiKey = TEST_KEY,
            )
            val turn1Reasoning = "先检索本地文章\n 确认结果后再回答"
            val turn1 = sseReply(
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"role":"assistant","content":"","reasoning_content":"先检索本地文章"},"finish_reason":""}]}""",
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":"","reasoning_content":"\n"},"finish_reason":""}]}""",
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":"","reasoning_content":" "},"finish_reason":null}]}""",
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":"","reasoning_content":"确认结果后再回答"},"finish_reason":null}]}""",
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":"","tool_calls":[{"index":0,"id":"call_hy_1","type":"function","function":{"name":"search_articles","arguments":""}}]},"finish_reason":null}]}""",
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""",
                """{"id":"hy-1","object":"chat.completion.chunk","created":0,"model":"hy4-flash","usage":{"prompt_tokens":10,"completion_tokens":15,"total_tokens":25}}""",
                "[DONE]",
            )
            val cardJson = """{"kind":"RESULTS","text":"找到文章","outputs":{"articles":{"articles":[{"articleId":"a","reason":"Matched"}]}}}"""
            val turn2 = sseReply(
                """{"id":"hy-2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"role":"assistant","content":"","reasoning_content":"组织回复"},"finish_reason":""}]}""",
                """{"id":"hy-2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":${nanoJson.encodeToString(cardJson.take(28))}},"finish_reason":null}]}""",
                """{"id":"hy-2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":${nanoJson.encodeToString(cardJson.drop(28))}},"finish_reason":null}]}""",
                """{"id":"hy-2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
                """{"id":"hy-2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{},"finish_reason":""}]}""",
                """{"id":"hy-2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":null,"usage":{"prompt_tokens":20,"completion_tokens":10,"total_tokens":30}}""",
                "[DONE]",
            )
            val script = HttpScript(turn1, turn2)
            val events = KoogAssistantRuntime(
                capabilities = testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()),
                httpClient = script::client,
            ).run(request = AssistantTurnRequest("找文章"), connection = hunyuan).toList()

            assertEquals(listOf("/v1/chat/completions", "/v1/chat/completions"), script.paths)
            assertEquals(JsonPrimitive("hy4-flash"), script.requests[0]["model"])
            val replayedAssistant = (script.requests[1]["messages"] as JsonArray)
                .map { it.jsonObject }
                .first { it["role"] == JsonPrimitive("assistant") }
            assertEquals(JsonPrimitive(turn1Reasoning), replayedAssistant["reasoning_content"])
            assertEquals(listOf("找到", "文章"), events.filterIsInstance<AssistantRunEvent.ReplyDelta>().map { it.text })
            assertFalse(events.any { it is AssistantRunEvent.ReplyDelta && "组织回复" in it.text })
            assertTrue(events.any { it is AssistantRunEvent.ContentReady && it.content is ArticleSearchContent })
            assertEquals(AssistantRunEvent.Completed, events.last())

            // Connection probe also replays reasoning_content and accepts streamed reasoning + text ack.
            val probeScript = HttpScript(
                chatToolCalls(
                    name = "nano_echo",
                    "call_probe_1" to """{"value":"nano-capability"}""",
                    reasoning = "先调用探针工具\n验证连接",
                ),
                sseReply(
                    """{"id":"hy-p2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"role":"assistant","content":"","reasoning_content":"工具返回正常"},"finish_reason":""}]}""",
                    """{"id":"hy-p2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[{"index":0,"delta":{"content":"OK"},"finish_reason":"stop"}]}""",
                    """{"id":"hy-p2","object":"chat.completion.chunk","created":0,"model":"hy4-flash","choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""",
                    "[DONE]",
                ),
            )
            val probeResult = NanoConnectionProbe(
                connection = { hunyuan },
                httpClient = probeScript::client,
            ).verify()
            assertTrue(probeResult.success, probeResult.error?.toString())
            val probeReplayed = (probeScript.requests[1]["messages"] as JsonArray)
                .map { it.jsonObject }
                .first { it["role"] == JsonPrimitive("assistant") }
            assertEquals(JsonPrimitive("先调用探针工具\n验证连接"), probeReplayed["reasoning_content"])
        }
    }

    @Test
    fun assistantRunKeepsContentPublishedTrueAcrossReplyReset() = runTest {
        val dummyContent = object : AssistantContent {
            override val retainedBytes = 0
            override fun historySnapshot(): AssistantHistorySnapshot? = null
        }
        val events = assistantRunEvents(request = AssistantTurnRequest("Test")) { emit ->
            emit(AssistantRunEvent.ContentReady(dummyContent))
            emit(AssistantRunEvent.ReplyDelta("draft"))
            emit(AssistantRunEvent.ReplyReset)
            throw AssistantException(AssistantError.NETWORK)
        }.toList()
        assertEquals(AssistantRunEvent.Failed(AssistantError.STREAM_INTERRUPTED), events.last())
    }

    private fun replayVisibleText(events: List<AssistantRunEvent>): String =
        events.fold(StringBuilder()) { acc, event ->
            when (event) {
                is AssistantRunEvent.ReplyDelta -> acc.append(event.text)
                AssistantRunEvent.ReplyReset -> acc.clear()
                else -> acc
            }
        }.toString()
}
