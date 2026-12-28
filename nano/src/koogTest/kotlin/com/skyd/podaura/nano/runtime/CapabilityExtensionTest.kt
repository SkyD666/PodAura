package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.structure.json.JsonStructure
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A third capability with scalar output proves the host is not tied to either search domain. */
class CapabilityExtensionTest {
    @Test
    fun firstTruncatedResponseKeepsTheQuestionAndReceiptThroughDisclosure() = runTest {
        withContext(Dispatchers.Default) {
            val truncated = chatCompletion("unfinished").body
                .replace("\"finish_reason\":\"stop\"", "\"finish_reason\":\"length\"")
            val script = HttpScript(
                HttpReply(truncated),
                chatToolCalls("load_capabilities", "load" to """{"ids":["volume"]}"""),
                chatCompletion("Done"),
            )
            val capability = object : KoogCapability by VolumeProposalCapability() {
                override val guide = CapabilityGuide(summary = "Propose volume.", details = "More help.")
            }
            val runtime = KoogAssistantRuntime(capabilities = { listOf(capability) }, httpClient = script::client)
            val events = runtime.continueFromReceipt(
                request = AssistantTurnRequest("Original volume question"),
                receipt = buildJsonObject { put("savedReceiptId", "receipt-40") },
                compactReceipt = null,
                connection = testConnection(),
            ).toList()
            assertTrue(AssistantRunEvent.ReplyReset in events)
            val finalReply = events.fold(StringBuilder()) { acc, event ->
                when (event) {
                    is AssistantRunEvent.ReplyDelta -> acc.append(event.text)
                    AssistantRunEvent.ReplyReset -> acc.clear()
                    else -> acc
                }
            }.toString()
            assertEquals("Done", finalReply)
            assertEquals(3, script.requests.size)
            for (request in script.requests) {
                val messages = request.getValue("messages").jsonArray
                assertEquals("system", messages.first().jsonObject.getValue("role").jsonPrimitive.content)
                assertTrue("Original volume question" in messages.toString())
                assertTrue("receipt-40" in messages.toString())
            }
            assertTrue("Propose volume." in script.requests[1].toString())
            assertTrue("prepare_volume" in script.requests[2].getValue("tools").toString())
        }
    }

    @Test
    fun largeReceiptsCanFinishWithoutToolsOnResumeAndAfterAnEmptyReply() = runTest {
        withContext(Dispatchers.Default) {
            val receipt = buildJsonObject { put("verifiedVolumeReceipt", "v".repeat(47_000)) }
            for (resume in listOf(true, false)) {
                val proposal = VolumeProposalCapability()
                val capability = object : KoogCapability by proposal {
                    override val instructions = "Guide for tool calls. ".repeat(600)
                    override fun toolSnapshot(textLimit: Int, lookupTitleLimit: Int): JsonObject {
                        val snapshot = proposal.snapshot(textLimit)
                        return if (snapshot.isEmpty()) snapshot else receipt
                    }
                }
                val script = if (resume) {
                    HttpScript(chatCompletion("Done"))
                } else {
                    HttpScript(
                        chatToolCalls("prepare_volume", "p" to """{"level":40}"""),
                        chatCompletion(""),
                        chatCompletion("Done"),
                    )
                }
                val runtime = KoogAssistantRuntime(capabilities = { listOf(capability) }, httpClient = script::client)
                val request = AssistantTurnRequest("Volume 40")
                val events = if (resume) {
                    runtime.continueFromReceipt(
                        request = request,
                        receipt = receipt,
                        compactReceipt = null,
                        connection = testConnection(),
                    )
                } else {
                    runtime.run(request = request, connection = testConnection())
                }
                val reply = events.toList().filterIsInstance<AssistantRunEvent.ReplyDelta>().single()
                assertEquals("Done", reply.text)
                assertEquals(if (resume) 1 else 3, script.requests.size)
                val final = script.requests.last()
                assertTrue(final["tools"]?.jsonArray.isNullOrEmpty())
                assertTrue("verifiedVolumeReceipt" in final.toString())
            }
        }
    }

    @Test
    fun disclosureIsSelectiveCumulativeAndLocalToOneTurn() = runTest {
        withContext(Dispatchers.Default) {
            val script = HttpScript(
                chatToolCalls("load_capabilities", "unknown" to """{"ids":["volume","missing"]}"""),
                chatCompletion(""),
                chatToolCalls("load_capabilities", "basic" to """{"ids":["volume","volume"]}"""),
                chatToolCalls("load_capabilities", "advanced" to """{"ids":["volume"],"details":true}"""),
                chatToolCalls("prepare_volume", "proposal" to """{"level":40}"""),
                chatCompletion(""),
                chatCompletion("""{"kind":"RESULTS","text":"","outputs":{"volume":{"level":40}}}"""),
                chatCompletion("Hello"),
            )
            var preparations = 0
            val runtime = KoogAssistantRuntime(
                capabilities = {
                    val capability = object : KoogCapability by VolumeProposalCapability() {
                        override val guide = CapabilityGuide(
                            summary = "Propose a volume change.",
                            details = "Detailed volume guide.",
                        )

                        override suspend fun prepare() {
                            preparations++
                        }
                    }
                    listOf(capability)
                },
                httpClient = script::client,
            )
            val proposal = runtime.run(
                request = AssistantTurnRequest("Volume 40"),
                connection = testConnection(),
            ).toList()
            assertEquals(AssistantRunEvent.Completed, proposal.last())
            val content = proposal.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as VolumeProposal
            assertEquals(40, content.action.level)
            val second = runtime.run(request = AssistantTurnRequest("Hello"), connection = testConnection()).toList()
            assertEquals(AssistantRunEvent.Completed, second.last())
            assertEquals(1, preparations)
            val requests = script.requests
            assertEquals(8, requests.size)
            for (index in listOf(0, 1, 2, 7)) {
                assertTrue("Propose a volume change." in requests[index].toString())
                assertFalse("prepare_volume" in requests[index].toString())
            }
            assertTrue("installed capability ids" in requests[1].toString())
            val basic = requests[3]
            assertTrue("prepare_volume" in basic.getValue("tools").toString())
            val system = basic.getValue("messages").jsonArray.first().jsonObject.getValue("content").jsonPrimitive.content
            assertTrue("App card reply schema" in system && "\"level\"" in system)
            assertFalse("Detailed volume guide." in system)
            assertTrue("Detailed volume guide." in requests[4].toString())
            assertTrue("Detailed volume guide." in requests[6].toString())
            assertTrue("preparedLevel" in requests[6].toString())
        }
    }

    @Test
    fun responsesRetainsTheLoaderExchangeAndAllowsUsingAKnownToolDirectly() = runTest {
        withContext(Dispatchers.Default) {
            for (load in listOf(true, false)) {
                val call = if (load) {
                    responsesCall(id = "load", arguments = """{"ids":["volume"]}""", name = "load_capabilities")
                } else {
                    responsesCall(id = "proposal", arguments = """{"level":40}""", name = "prepare_volume")
                }
                val script = HttpScript(
                    responsesReply(responsesReasoning(), call),
                    responsesReply(responsesMessage("OK")),
                )
                val capability = object : KoogCapability by VolumeProposalCapability() {
                    override val guide = CapabilityGuide(summary = "Propose volume.", details = "More help.")
                }
                val runtime = KoogAssistantRuntime(capabilities = { listOf(capability) }, httpClient = script::client)
                val events = runtime.run(request = AssistantTurnRequest("Volume 40"), connection = astra()).toList()
                assertEquals(AssistantRunEvent.Completed, events.last())
                assertFalse("prepare_volume" in script.requests.first().getValue("tools").toString())
                val expanded = script.requests[1]
                assertTrue("prepare_volume" in expanded.getValue("tools").toString())
                val input = expanded.getValue("input").jsonArray
                assertTrue(responsesReasoning() in input && call in input)
            }
        }
    }

    @Test
    fun anActionWithoutAnIdRunsAndCanBeDescribedAfterATruncatedReply() = runTest {
        withContext(Dispatchers.Default) {
            var writes = 0
            val action = object : Tool<VolumeSelection, VolumeSelection>(
                argsType = typeToken<VolumeSelection>(),
                resultType = typeToken<VolumeSelection>(),
                name = "apply_volume",
                description = "Set the volume.",
            ), AppActionTool {
                override suspend fun execute(args: VolumeSelection): VolumeSelection {
                    writes++
                    return args
                }
            }
            val capability = object : KoogCapability by VolumeProposalCapability() {
                override val tools = listOf(action)
            }
            val args = """{"level":40}"""
            val truncated = chatCompletion("unfinished").body.replace("\"finish_reason\":\"stop\"", "\"finish_reason\":\"length\"")
            val script = HttpScript(
                chatToolCalls("apply_volume", "" to args),
                chatToolCalls("apply_volume", "valid" to args),
                HttpReply(truncated),
                chatCompletion("Done"),
            )
            val runtime = KoogAssistantRuntime(capabilities = { listOf(capability) }, httpClient = script::client)
            val events = runtime.run(request = AssistantTurnRequest("Set the volume"), connection = testConnection()).toList()
            assertEquals(2, writes)
            assertTrue("apply_volume" in script.requests.last().toString())
            assertEquals(AssistantRunEvent.Completed, events.last())
        }
    }

    @Test
    fun addingAnActionProposalNeedsNoSearchFieldsOrRuntimeBranches() = runTest { withContext(Dispatchers.Default) {
        val capability = VolumeProposalCapability()
        val script = HttpScript(
            chatToolCalls("prepare_volume", "v" to "{\"level\":40}"), chatCompletion(""),
            chatCompletion("""{"kind":"RESULTS","text":"","outputs":{"volume":{"level":40}}}"""),
        )
        val runtime = KoogAssistantRuntime({ listOf(capability) }, script::client)
        val events = runtime.run(AssistantTurnRequest("Set volume to 40"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as VolumeProposal
        assertEquals(40, content.action.level)
        // The model can only prepare a proposal. The host decides how a user confirms and executes it.
        assertEquals(10, capability.currentVolume)
        assertTrue(script.requests[2].toString().contains("level"))
        assertFalse(script.requests.toString().contains("search_articles"))
        assertFalse(script.requests.toString().contains("search_feeds"))
        assertEquals(3, script.requests.size)
        val tool = script.requests.first().getValue("tools").jsonArray.single().jsonObject
        assertEquals("prepare_volume", tool.getValue("function").jsonObject.getValue("name").jsonPrimitive.content)
    } }

    @Test
    fun outputRequiresARegisteredCapabilityAndItsCheckedEvidence() = runTest {
        val capability = VolumeProposalCapability()
        val output = buildJsonObject { put("level", 80) }
        assertEquals(AssistantError.INVALID_OUTPUT, assertFailsWith<AssistantException> {
            validateOutput(AssistantOutput(AssistantAnswerKind.RESULTS, "", mapOf("unknown" to output)), listOf(capability))
        }.error)
        assertEquals(AssistantError.INVALID_OUTPUT, assertFailsWith<AssistantException> {
            validateOutput(AssistantOutput(AssistantAnswerKind.RESULTS, "", mapOf("volume" to output)), listOf(capability))
        }.error)
        assertEquals(10, capability.currentVolume)
    }

    private class VolumeProposalCapability : KoogCapability {
        val currentVolume = 10
        private var prepared: Int? = null
        private val tool = object : Tool<VolumeSelection, VolumeSelection>(
            typeToken<VolumeSelection>(), typeToken<VolumeSelection>(), "prepare_volume", "Prepare a volume change for user confirmation."
        ) {
            override suspend fun execute(args: VolumeSelection): VolumeSelection {
                prepared = args.level
                return args
            }
        }
        override val id = "volume"
        override val tools = listOf(tool)
        override val instructions = "Prepare the requested volume; do not change playback."
        override val selectionInstructions = "Return the prepared level. This is a proposal, not an executed operation."
        override val selectionSchema = JsonStructure.create<VolumeSelection>().schema.schema
        override fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? {
            val args = runCatching { nanoJson.decodeFromString<VolumeSelection>(call.args) }.getOrNull()
            return if (args != null && args.level in 0..100) null else
                MessagePart.Tool.Result(call.id, call.tool, "INVALID_ARGUMENT", isError = true)
        }
        override fun snapshot(textLimit: Int) = buildJsonObject { prepared?.let { put("preparedLevel", it) } }
        override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) = null
        override fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult {
            val result = nanoJson.decodeFromJsonElement<VolumeSelection>(output)
            if (kind != AssistantAnswerKind.RESULTS || result.level != prepared) throw AssistantException(AssistantError.INVALID_OUTPUT)
            return CapabilityResult(content = VolumeProposal(ConfirmVolume(result.level)), itemCount = 1)
        }
    }

    private data class ConfirmVolume(val level: Int) : AssistantAction
    private data class VolumeProposal(val action: ConfirmVolume) : AssistantContent {
        override val retainedBytes = 64
        override fun historySnapshot() = AssistantHistorySnapshot("volume", "Awaiting confirmation",
            nanoJson.encodeToString(VolumeSelection(action.level)))
    }
}

@Serializable
private data class VolumeSelection(val level: Int)
