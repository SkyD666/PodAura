package com.skyd.podaura.nano.settings

import com.skyd.nano.resources.Res
import com.skyd.nano.resources.ic_model_claude
import com.skyd.nano.resources.ic_model_deepseek
import com.skyd.nano.resources.ic_model_gemini
import com.skyd.nano.resources.ic_model_grok
import com.skyd.nano.resources.ic_model_hunyuan
import com.skyd.nano.resources.ic_model_openai
import com.skyd.podaura.nano.core.AssistantModelCatalog
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.normalizeAssistantBaseUrl
import org.jetbrains.compose.resources.DrawableResource

/** Form defaults only. Saved connections never consult this catalogue at execution time. */
data class AssistantProviderPreset(
    val id: String,
    val displayName: String,
    val baseUrl: String,
    val protocol: AssistantProtocol,
    val models: List<String>,
    val icon: DrawableResource,
    val defaultModelId: String = models.first(),
)

object AssistantProviderPresets {
    const val CUSTOM = "custom"

    // Official documentation checked 2026-11-15 (Hunyuan via TokenHub checked 2026-12-29).
    val entries = listOf(
        AssistantProviderPreset(
            id = "openai",
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1/",
            protocol = AssistantProtocol.OPENAI_COMPATIBLE,
            models = AssistantModelCatalog.openAiResponses,
            icon = Res.drawable.ic_model_openai,
        ),
        AssistantProviderPreset(
            id = "deepseek",
            displayName = "DeepSeek",
            baseUrl = "https://api.deepseek.com/",
            protocol = AssistantProtocol.OPENAI_COMPATIBLE,
            models = AssistantModelCatalog.deepSeek,
            icon = Res.drawable.ic_model_deepseek,
        ),
        AssistantProviderPreset(
            id = "claude",
            displayName = "Claude",
            baseUrl = "https://api.anthropic.com/v1/",
            protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
            models = AssistantModelCatalog.claude,
            icon = Res.drawable.ic_model_claude,
        ),
        AssistantProviderPreset(
            id = "gemini",
            displayName = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/",
            protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
            models = AssistantModelCatalog.gemini,
            icon = Res.drawable.ic_model_gemini,
        ),
        AssistantProviderPreset(
            id = "grok",
            displayName = "Grok",
            baseUrl = "https://api.x.ai/v1/",
            protocol = AssistantProtocol.OPENAI_COMPATIBLE,
            models = AssistantModelCatalog.grok,
            icon = Res.drawable.ic_model_grok,
        ),
        AssistantProviderPreset(
            id = "hunyuan",
            displayName = "Hunyuan",
            baseUrl = "https://tokenhub.tencentmaas.com/v1/",
            protocol = AssistantProtocol.OPENAI_COMPATIBLE,
            models = AssistantModelCatalog.hunyuan,
            icon = Res.drawable.ic_model_hunyuan,
        ),
    )

    fun find(id: String?) = entries.firstOrNull { it.id == id }

    /** Exact normalized endpoints only; custom and unknown explicit IDs are never re-identified. */
    fun selection(settings: AssistantSettings): String? {
        settings.providerId?.let { return it }
        if (settings.baseUrl.isBlank()) return null
        val address = runCatching {
            normalizeAssistantBaseUrl(input = settings.baseUrl, protocol = settings.protocol)
        }.getOrNull() ?: return CUSTOM
        return entries.firstOrNull { it.baseUrl == address }?.id ?: when (address) {
            "https://api.deepseek.com/v1/" -> "deepseek"
            "https://generativelanguage.googleapis.com/v1beta/openai/" -> "gemini"
            else -> CUSTOM
        }
    }
}
