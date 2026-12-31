package com.skyd.podaura.nano.runtime

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import kotlinx.serialization.Serializable

internal data class CapabilityGuide(
    val summary: String,
    val details: String,
    val initiallyLoaded: Boolean = false,
)

@Serializable
private data class LoadCapabilities(val ids: List<String>, val details: Boolean = false)

/** Disclosure lasts one turn. The installed capabilities remain the authority for tool access. */
internal class CapabilityCatalog(val all: List<KoogCapability>) {
    private val byId = all.associateBy { it.id }
    private val owners = all.flatMap { owner -> owner.tools.map { it.name to owner } }.toMap()
    private val loadedIds = mutableSetOf<String>()
    private val detailedIds = mutableSetOf<String>()
    val loaded get() = all.filter { it.id in loadedIds }
    val deferred get() = all.filterNot { it.id in loadedIds }

    // Each set only grows, so a change means the next request needs new instructions.
    val revision get() = loadedIds.size + detailedIds.size

    private val loader = object : Tool<LoadCapabilities, List<String>>(
        argsType = typeToken<LoadCapabilities>(),
        resultType = typeToken<List<String>>(),
        name = "load_capabilities",
        description = "Load tools and current data for one or more capability ids. Set details=true for advanced usage. Loading performs no app actions.",
    ) {
        override suspend fun execute(args: LoadCapabilities): List<String> {
            if (args.ids.isEmpty() || args.ids.any { it !in byId }) {
                fail("Expected one or more installed capability ids from ${byId.keys}")
            }
            val ids = args.ids.distinct()
            for (id in ids) {
                val capability = byId.getValue(id)
                load(capability)
                if (args.details && capability.guide != null) {
                    detailedIds.add(id)
                }
            }
            // The prompt builder fits the requested data alongside the other results in this batch.
            return ids
        }
    }

    val tools = buildList {
        all.forEach { addAll(it.tools) }
        if (all.any { it.guide != null }) add(loader)
    }
    val toolsByName = tools.associateBy { it.name }
    val descriptors
        get() = tools.filter { it === loader || owners.getValue(it.name).id in loadedIds }
            .map { it.descriptor }

    init {
        require(byId.size == all.size)
        require(toolsByName.size == tools.size)
    }

    suspend fun prepare() {
        for (capability in all) {
            val guide = capability.guide
            if (guide == null || guide.initiallyLoaded) load(capability)
        }
    }

    fun details(id: String): String? = byId[id]?.guide?.details?.takeIf { id in detailedIds }

    fun requestedSnapshots(result: MessagePart.Tool.Result): List<KoogCapability> {
        if (result.isError || toolsByName[result.tool] !== loader) return emptyList()
        return nanoJson.decodeFromString<List<String>>(result.output).map(byId::getValue)
    }

    private suspend fun load(capability: KoogCapability) {
        if (capability.id in loadedIds) return
        capability.prepare()
        loadedIds.add(capability.id)
    }

    suspend fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? {
        val owner = owners[call.tool] ?: return null
        // A model that already knows an installed tool can use it without a discovery round trip.
        load(owner)
        return (toolsByName[call.tool] as? AdmittingTool)?.admit(call)
    }
}
