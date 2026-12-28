package com.skyd.podaura.nano.runtime

import ai.koog.http.client.KoogHttpClient
import ai.koog.http.client.ktor.KtorKoogHttpClient
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.runtime.client.NanoOpenAiChatWire
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/** Dedicated engines have platform-level connection retries and redirects disabled. */
internal expect fun createNanoHttpClient(): HttpClient

/** Per-transport wire adapter isolating provider JSON and SSE quirks from NanoHttpClient. */
internal interface NanoWireProtocol {
    val interceptsNonStreamingResponse: Boolean get() = true

    fun request(raw: String): String = raw

    fun response(raw: String): String = raw

    fun openStream(): NanoStreamGuard
}

/** Per-SSE-stream guard validated inside dataFilter and finalized downstream of Koog's channelFlow. */
internal interface NanoStreamGuard {
    /** Return null to suppress forwarding to Koog, or the (optionally rewritten) JSON payload. */
    fun accept(raw: String): String?

    /** Run downstream of Koog's channelFlow after buffered deltas are delivered. */
    fun finish()

    /** Release any per-stream state on completion, error, or cancellation. */
    fun close() = Unit
}

/** Add application budgets and protocol validation around Koog's dedicated HTTP client. */
internal class NanoHttpFactory(
    baseClient: HttpClient,
    private val protocol: AssistantProtocol = AssistantProtocol.OPENAI_COMPATIBLE,
    private val wireProtocol: NanoWireProtocol = NanoOpenAiChatWire(),
) : KoogHttpClient.Factory, AutoCloseable {
    private var owned: KoogHttpClient? = null
    @Volatile
    private var activeGuard: NanoStreamGuard? = null
    private val factory = KtorKoogHttpClient.Factory(baseClient)

    fun finishStream() {
        val guard = activeGuard
        activeGuard = null
        try {
            guard?.finish()
        } finally {
            guard?.close()
        }
    }

    fun clearStream() {
        val guard = activeGuard
        activeGuard = null
        guard?.close()
    }

    private fun registerStream(guard: NanoStreamGuard) {
        activeGuard?.close()
        activeGuard = guard
    }

    override fun create(
        clientName: String,
        baseUrl: String,
        headers: Map<String, String>,
        queryParameters: Map<String, String>,
        requestTimeoutMillis: Long,
        connectTimeoutMillis: Long,
        socketTimeoutMillis: Long,
        json: Json,
    ): KoogHttpClient {
        check(owned == null)
        return NanoHttpClient(
            delegate = factory.create(
                clientName = clientName,
                baseUrl = baseUrl,
                headers = if (protocol == AssistantProtocol.GEMINI_GENERATE_CONTENT) {
                    headers + mapOf("x-goog-api-key" to queryParameters.getValue("key"))
                } else {
                    headers
                },
                queryParameters = if (protocol == AssistantProtocol.GEMINI_GENERATE_CONTENT) {
                    queryParameters - "key"
                } else {
                    queryParameters
                },
                requestTimeoutMillis = requestTimeoutMillis,
                connectTimeoutMillis = connectTimeoutMillis,
                socketTimeoutMillis = socketTimeoutMillis,
                json = json,
            ),
            json = json,
            wire = wireProtocol,
            onStreamOpen = ::registerStream,
        ).also { owned = it }
    }

    override fun close() {
        clearStream()
        owned?.close()
        owned = null
    }
}

private class NanoHttpClient(
    private val delegate: KoogHttpClient,
    private val json: Json,
    private val wire: NanoWireProtocol,
    private val onStreamOpen: (NanoStreamGuard) -> Unit,
) : KoogHttpClient by delegate {
    private var closed = false

    override fun close() {
        if (!closed) {
            closed = true
            delegate.close()
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun <T : Any> prepareBody(body: T, bodyType: KClass<T>): String {
        val serialized = if (body is String) {
            body
        } else {
            json.encodeToString(
                serializer = json.serializersModule.serializer(
                    kClass = bodyType,
                    typeArgumentsSerializers = emptyList(),
                    isNullable = false,
                ),
                value = body,
            )
        }
        if (serialized.encodeToByteArray().size > AssistantLimits.PROMPT_BYTES) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        val prepared = wire.request(serialized)
        if (prepared.encodeToByteArray().size > AssistantLimits.PROMPT_BYTES) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
        return prepared
    }

    @OptIn(ExperimentalSerializationApi::class)
    override suspend fun <T : Any, R : Any> post(
        path: String,
        requestBody: T,
        requestBodyType: KClass<T>,
        responseType: KClass<R>,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): R {
        val body = prepareBody(body = requestBody, bodyType = requestBodyType)
        if (!wire.interceptsNonStreamingResponse) {
            return delegate.post(
                path = path,
                requestBody = body,
                requestBodyType = String::class,
                responseType = responseType,
                parameters = parameters,
                headers = headers,
            )
        }
        // Validate terminal status before the SDK can turn a failed response into a tool call.
        val raw = delegate.post(
            path = path,
            requestBody = body,
            requestBodyType = String::class,
            responseType = String::class,
            parameters = parameters,
            headers = headers,
        )
        val validated = wire.response(raw)
        @Suppress("UNCHECKED_CAST")
        return json.decodeFromString(
            json.serializersModule.serializer(
                kClass = responseType,
                typeArgumentsSerializers = emptyList(),
                isNullable = false,
            ),
            validated,
        ) as R
    }

    override fun <T : Any, R : Any, O : Any> sse(
        path: String,
        requestBody: T,
        requestBodyType: KClass<T>,
        dataFilter: (String?) -> Boolean,
        decodeStreamingResponse: (String) -> R,
        processStreamingChunk: (R) -> O?,
        parameters: Map<String, String>,
        headers: Map<String, String>,
    ): Flow<O> = flow {
        val body = prepareBody(body = requestBody, bodyType = requestBodyType)
        val guard = wire.openStream()
        // Terminal validation runs downstream of Koog's channelFlow so EOF or protocol failures
        // still deliver already-buffered partial deltas before failing.
        onStreamOpen(guard)
        var pendingChunk: String? = null
        delegate.sse(
            path = path,
            requestBody = body,
            requestBodyType = String::class,
            dataFilter = { raw ->
                pendingChunk = null
                if (raw.isNullOrBlank()) return@sse false
                val accepted = guard.accept(raw) ?: return@sse false
                pendingChunk = accepted
                dataFilter(accepted)
            },
            decodeStreamingResponse = { raw ->
                val chunk = pendingChunk ?: raw
                pendingChunk = null
                decodeStreamingResponse(chunk)
            },
            processStreamingChunk = processStreamingChunk,
            parameters = parameters,
            headers = headers,
        ).collect { emit(it) }
    }
}
