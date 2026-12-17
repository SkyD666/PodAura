package com.skyd.podaura.model.repository.feed

import com.skyd.podaura.model.repository.article.ArticleRepository.RefreshFeedsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import kotlin.coroutines.EmptyCoroutineContext

/** Cross-process coordination is optional. In-process refreshes use the local mutex and result. */
internal class FeedRefreshStorage(
    directory: String,
    private val acquireLock: suspend () -> AutoCloseable
) {
    val file = directory.toPath().resolve("refresh.json")
    val temporary = directory.toPath().resolve("refresh.tmp")

    suspend fun lock() = acquireLock()
}

/** Only refresh-all entry points participate. Single feeds and groups remain independent. */
class FeedRefreshCoordinator internal constructor(
    private val storage: FeedRefreshStorage? = null,
    private val allFeedUrls: suspend () -> List<String>,
) {
    private val storageContext = if (storage == null) EmptyCoroutineContext else Dispatchers.IO
    private val lock = Mutex()
    private val active = MutableStateFlow(false)
    internal val refreshing = active.asStateFlow()
    private val local = MutableStateFlow(Completion())
    private val pageGeneration = MutableStateFlow(0L)
    internal val joinedRefreshes = pageGeneration.asStateFlow()

    // Store fingerprints only, since feed URLs may contain credentials.
    @Serializable
    private data class Completion(
        val sequence: Long = 0,
        val covered: Map<String, Long> = emptyMap(),
        val failed: Set<String> = emptySet(),
    )

    internal suspend fun run(
        feedUrls: suspend () -> List<String>,
        onStarted: (suspend () -> Unit)? = null,
        full: Boolean = false,
        refresh: suspend (List<String>) -> Unit,
    ): Boolean {
        // A concurrent incremental refresh cannot satisfy a request for the entire feed.
        val before = if (full) {
            null
        } else {
            withContext(storageContext) { readCompletion().sequence }
        }
        // The feed list already observes progress. Only its first click should emit UI events.
        if (onStarted == null) lock.lock() else if (!lock.tryLock()) return false
        try {
            active.value = true
            onStarted?.invoke()
            withContext(storageContext) {
                storage?.lock().use {
                    runRemaining(before = before, urls = feedUrls(), refresh = refresh)
                }
            }
            return true
        } finally {
            active.value = false
            lock.unlock()
        }
    }

    private suspend fun runRemaining(
        before: Long?,
        urls: List<String>,
        refresh: suspend (List<String>) -> Unit,
    ) {
        // Only a completion published while this request waited counts. A cancelled owner
        // publishes nothing, so its waiter automatically takes over the unfinished request.
        val previous = readCompletion()
        val keys = urls.associateWith(::key)
        // A narrower request omits muted feeds. Only a complete subscription snapshot
        // can distinguish those from deleted feeds, including deletion of the last feed.
        val missing = previous.covered.keys - keys.values.toSet()
        val deleted = if (missing.isEmpty()) {
            emptySet()
        } else {
            missing - allFeedUrls().mapTo(mutableSetOf(), ::key)
        }
        val (joined, remaining) = urls.partition {
            before != null && (previous.covered[keys.getValue(it)] ?: 0L) > before
        }
        // A shared receipt can come from a different Room instance. Its sequence
        // can restart after file recovery, so invalidate with a local generation.
        if (storage != null && joined.isNotEmpty()) {
            pageGeneration.value++
        }
        val failures = joined.filterTo(mutableListOf()) { keys.getValue(it) in previous.failed }
        if (remaining.isNotEmpty()) {
            try {
                refresh(remaining)
            } catch (error: RefreshFeedsException) {
                failures += error.failedUrls
            }
        }
        if (remaining.isNotEmpty() || deleted.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            // A narrower waiter may add feeds while a third request still needs the
            // original outcome of a muted feed. Only advance sources actually fetched.
            val sequence = previous.sequence + 1
            val updated = remaining.associate { keys.getValue(it) to sequence }
            val result = Completion(
                sequence = sequence,
                covered = previous.covered - deleted + updated,
                failed = previous.failed - deleted - updated.keys + failures.map(keys::getValue),
            )
            if (storage == null) {
                local.value = result
            } else {
                FileSystem.SYSTEM.write(storage.temporary) { writeUtf8(Json.encodeToString(result)) }
                FileSystem.SYSTEM.atomicMove(storage.temporary, storage.file)
            }
        }
        if (failures.isNotEmpty()) throw RefreshFeedsException.forFeeds(failures)
    }

    private fun key(url: String) = if (storage == null) url else url.encodeUtf8().sha256().hex()

    private fun readCompletion(): Completion {
        val file = storage?.file ?: return local.value
        if (!FileSystem.SYSTEM.exists(file)) return Completion()
        return try {
            FileSystem.SYSTEM.read(file) { Json.decodeFromString<Completion>(readUtf8()) }
        } catch (_: SerializationException) {
            // A damaged receipt must not permanently disable all refresh entry points.
            Completion()
        }
    }
}
