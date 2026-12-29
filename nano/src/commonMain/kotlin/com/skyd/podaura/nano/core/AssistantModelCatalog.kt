package com.skyd.podaura.nano.core

import io.ktor.http.Url

internal object AssistantModelCatalog {
    // Picker order, with each provider's default first.
    val openAiResponses = listOf(
        "gpt-6.2-astra",
        "gpt-6.2-sol",
        "gpt-6-astra",
        "gpt-6.1-sol",
        "gpt-6.1-terra",
        "gpt-6-luna",
    )
    val deepSeek = listOf("deepseek-flash", "deepseek-v4-pro")
    val claude = listOf("claude-sonnet-5-5", "claude-haiku-5-5", "claude-opus-5-5")
    val gemini = listOf(
        "gemini-4-hydrogen",
        "gemini-4-carbon",
        "gemini-4-argon",
        "gemini-3.8-flash",
    )
    val grok = listOf("grok-4.7")
    val hunyuan = listOf("hy4-flash", "hy4", "hy3")

    private fun String.matchesHosts(vararg hosts: String): Boolean {
        val host = runCatching { Url(this).host }.getOrNull() ?: return false
        return hosts.any { host.equals(it, ignoreCase = true) }
    }

    class ModelPolicy(
        val protocols: Set<AssistantProtocol>,
        val models: List<String> = emptyList(),
        val matchesEndpoint: (String) -> Boolean = { true },
        val supportsReasoningEffort: Boolean = false,
        val timeouts: AssistantTimeouts = AssistantTimeouts.STANDARD,
    )

    // First match wins. Put model-specific declarations before protocol-wide defaults.
    private val policies = listOf(
        ModelPolicy(
            protocols = setOf(AssistantProtocol.OPENAI_COMPATIBLE),
            models = openAiResponses,
            matchesEndpoint = { it.matchesHosts("api.openai.com") },
            supportsReasoningEffort = true,
        ),
        ModelPolicy(
            protocols = setOf(
                AssistantProtocol.OPENAI_COMPATIBLE,
                AssistantProtocol.ANTHROPIC_MESSAGES,
            ),
            models = hunyuan,
            matchesEndpoint = {
                it.matchesHosts("tokenhub.tencentmaas.com", "tokenhub-intl.tencentmaas.com")
            },
            timeouts = AssistantTimeouts.EXTENDED,
        ),
        ModelPolicy(
            protocols = setOf(AssistantProtocol.GEMINI_GENERATE_CONTENT),
            timeouts = AssistantTimeouts.EXTENDED,
        ),
        ModelPolicy(
            protocols = setOf(AssistantProtocol.OPENAI_COMPATIBLE),
            matchesEndpoint = {
                it.startsWith(
                    "https://generativelanguage.googleapis.com/",
                    ignoreCase = true
                )
            },
            timeouts = AssistantTimeouts.EXTENDED,
        ),
    )

    fun policy(baseUrl: String, modelId: String, protocol: AssistantProtocol): ModelPolicy? {
        val model = modelId.trim()
        return policies.firstOrNull { policy ->
            protocol in policy.protocols &&
                    (policy.models.isEmpty() || policy.models.any {
                        model == it || model.startsWith("$it-")
                    }) && policy.matchesEndpoint(baseUrl)
        }
    }
}
