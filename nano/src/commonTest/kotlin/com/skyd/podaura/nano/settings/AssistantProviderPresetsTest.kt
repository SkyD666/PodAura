package com.skyd.podaura.nano.settings

import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.assistantEndpointPath
import com.skyd.podaura.nano.core.supportsAssistantReasoningEffort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AssistantProviderPresetsTest {
    @Test
    fun catalogueHasUniqueIdsAndUsableDefaultsWithoutChangingSavedModels() {
        val entries = AssistantProviderPresets.entries
        assertEquals(setOf("openai", "deepseek", "claude", "gemini", "grok", "hunyuan"), entries.map { it.id }.toSet())
        assertEquals(6, entries.size)
        entries.forEach { preset ->
            assertTrue(preset.defaultModelId in preset.models)
            assertEquals(preset.models.distinct(), preset.models)
            val saved = AssistantSettings(baseUrl = preset.baseUrl, modelId = "removed-model")
            assertEquals(preset.id, AssistantProviderPresets.selection(saved))
            assertEquals("removed-model", saved.modelId)
            assertEquals(AssistantProtocol.OPENAI_COMPATIBLE, saved.protocol)
        }
    }

    @Test
    fun explicitCustomAndUnknownProviderIdsRemainExplicitAndHostsAreNeverGuessed() {
        for (id in listOf("custom", "future-brand")) {
            assertEquals(id, AssistantProviderPresets.selection(AssistantSettings(
                baseUrl = "https://api.openai.com/v1/", modelId = "model", providerId = id,
            )))
        }
        for (url in listOf("https://api.openai.com.evil.example/v1/", "https://api.openai.com/other/")) {
            assertEquals("custom", AssistantProviderPresets.selection(AssistantSettings(baseUrl = url)))
        }
        assertEquals(null, AssistantProviderPresets.selection(AssistantSettings()))
        assertEquals("gemini", AssistantProviderPresets.selection(AssistantSettings(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/",
        )))
    }

    @Test
    fun geminiModelsUseTheirSelectedIdInTheGenerateContentEndpoint() {
        val preset = AssistantProviderPresets.find("gemini")!!
        assertFalse("gemini-3.5-flash" in preset.models)
        for (model in listOf("gemini-4-carbon", "gemini-4-argon")) {
            assertTrue(model in preset.models, model)
            val path = assistantEndpointPath(
                baseUrl = preset.baseUrl,
                modelId = model,
                protocol = preset.protocol,
            )
            assertEquals("models/$model:generateContent", path)
        }
    }

    @Test
    fun currentOpenAiToolModelsUseResponsesOnlyAtTheOfficialService() {
        val preset = AssistantProviderPresets.find("openai")!!
        assertEquals("gpt-6.2-astra", preset.defaultModelId)
        assertTrue("gpt-6.2-astra" in preset.models)
        assertTrue("gpt-6.2-sol" in preset.models)
        assertTrue("gpt-6.1-terra" in preset.models)
        for (model in preset.models) {
            assertEquals("responses", assistantEndpointPath(baseUrl = "https://api.openai.com/v1/", modelId = model))
            assertEquals("chat/completions", assistantEndpointPath(baseUrl = "https://gateway.example/v1/", modelId = model))
            assertEquals("responses", assistantEndpointPath(baseUrl = preset.baseUrl, modelId = " $model-test-snapshot "))
            assertEquals("chat/completions", assistantEndpointPath(baseUrl = "https://api.openai.com.example.org/v1/", modelId = model))
        }
    }

    @Test
    fun hunyuanModelsUseTokenHubChatCompletionsWithoutOpenAiReasoningEffort() {
        val preset = AssistantProviderPresets.find("hunyuan")!!
        assertEquals("Hunyuan", preset.displayName)
        assertEquals("https://tokenhub.tencentmaas.com/v1/", preset.baseUrl)
        assertEquals(AssistantProtocol.OPENAI_COMPATIBLE, preset.protocol)
        assertEquals("hy4-flash", preset.defaultModelId)
        assertEquals(listOf("hy4-flash", "hy4", "hy3"), preset.models)
        for (model in preset.models) {
            assertEquals(
                "chat/completions",
                assistantEndpointPath(
                    baseUrl = preset.baseUrl,
                    modelId = model,
                    protocol = preset.protocol,
                ),
            )
            assertFalse(
                supportsAssistantReasoningEffort(
                    baseUrl = preset.baseUrl,
                    modelId = model,
                    protocol = preset.protocol,
                )
            )
        }
        assertEquals(
            "hunyuan",
            AssistantProviderPresets.selection(AssistantSettings(baseUrl = "https://tokenhub.tencentmaas.com/v1/")),
        )
        for (url in listOf(
            "https://tokenhub-intl.tencentmaas.com/v1/",
            "https://tokenhub.tencentmaas.com.example.org/v1/",
        )) {
            assertEquals(
                AssistantProviderPresets.CUSTOM,
                AssistantProviderPresets.selection(AssistantSettings(baseUrl = url)),
            )
        }
    }
}
