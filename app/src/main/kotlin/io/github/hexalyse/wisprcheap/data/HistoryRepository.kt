package io.github.hexalyse.wisprcheap.data

import io.github.hexalyse.wisprcheap.core.history.HistoryArchive
import io.github.hexalyse.wisprcheap.core.history.HistoryEntry
import io.github.hexalyse.wisprcheap.core.history.Period
import io.github.hexalyse.wisprcheap.core.history.PeriodStats
import io.github.hexalyse.wisprcheap.core.history.UsageStats
import io.github.hexalyse.wisprcheap.core.pipeline.HistoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The history as shown by the app. */
data class HistoryView(
    /** Oldest first, including the entries kept for this session only. */
    val entries: List<HistoryEntry> = emptyList(),
    /** Stored entries that are too old to be in [entries]. */
    val older: Int = 0,
    /** False while the file is being read at startup. */
    val loaded: Boolean = false,
)

/**
 * The history file ([HistoryArchive]), read in the background when the app starts: only the last 30 days, unless
 * [loadOlder] asks for the rest. With history turned off, entries are kept for this session only.
 */
class HistoryRepository(
    file: File,
    scope: CoroutineScope,
    private val persist: () -> Boolean,
    /** Sync device id stamped on new entries (null when sync is off). */
    private val deviceId: () -> String? = { null },
    /** Called with persisted entries the user deleted (sync deletes them on the server too). */
    private val onDeleted: suspend (List<HistoryEntry>) -> Unit = {},
    /** Deletes a local failed-audio file if owned by the recordings store. */
    private val deleteAudio: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
) : HistoryStore {
    private val archive = HistoryArchive(file)
    private val lock = Mutex()
    private val _view = MutableStateFlow(HistoryView())
    private val _changes = MutableStateFlow(0)

    val view: StateFlow<HistoryView> = _view.asStateFlow()

    /** Goes up each time entries are added or deleted (not when they are read from the file). */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    init {
        scope.launch { load(HistoryArchive.recentSince(Instant.now(), ZoneId.systemDefault())) }
    }

    /** Reads the whole history in memory, until the app restarts. */
    suspend fun loadOlder() = load(since = "")

    private suspend fun load(since: String) = locked {
        try {
            archive.load(since)
        } catch (e: Exception) {
            onError("The history could not be read: ${e.message}")
        }
    }

    override suspend fun add(entry: HistoryEntry) {
        val stamped = if (entry.device == null) entry.copy(device = deviceId()) else entry
        locked {
            archive.add(stamped, persist())
            _changes.update { it + 1 }
        }
    }

    /** Entries of other devices (sync download), merged by date. */
    suspend fun addAll(entries: List<HistoryEntry>) = locked {
        if (archive.addAll(entries, persist()) > 0) _changes.update { it + 1 }
    }

    suspend fun delete(entry: HistoryEntry) {
        val wasPersistent = locked {
            archive.delete(entry).also { if (it != null) _changes.update { n -> n + 1 } }
        } ?: return
        deleteAudio(listOf(entry))
        if (wasPersistent) onDeleted(listOf(entry))
    }

    suspend fun clear() {
        val cleared = locked {
            archive.clear().also { _changes.update { it + 1 } }
        }
        deleteAudio(cleared.persisted + cleared.sessionOnly)
        if (cleared.persisted.isNotEmpty()) onDeleted(cleared.persisted)
    }

    private fun deleteAudio(entries: List<HistoryEntry>) =
        entries.forEach { e -> e.audioFile?.let { runCatching { deleteAudio(it) } } }

    /** Ids of the stored entries (only those take part in sync). */
    suspend fun ids(): Set<String> = locked { archive.ids() }

    /** See [HistoryArchive.own]. */
    suspend fun own(device: String, skip: Set<String>): List<HistoryEntry> = locked { archive.own(device, skip) }

    /** Statistics of every month, newest first. */
    suspend fun byMonth(): List<UsageStats> = locked { archive.byMonth(ZoneId.systemDefault()) }

    /** Statistics of a period. [ownOnly]: without the entries downloaded from other devices. */
    suspend fun stats(period: Period, ownOnly: Boolean): PeriodStats = locked {
        val zone = ZoneId.systemDefault()
        val device = deviceId()
        archive.stats(period, LocalDate.now(zone), zone) { !ownOnly || it.device == null || it.device == device }
    }

    /** Writes the whole history as JSONL (desktop-compatible) to [out]. */
    suspend fun export(out: OutputStream) = locked { archive.export(out) }

    /** Runs [block] alone on the archive, then shows its entries. */
    private suspend fun <T> locked(block: () -> T): T = lock.withLock {
        withContext(Dispatchers.IO) {
            block().also {
                val v = _view.value
                val entries = archive.entries
                if (!v.loaded || v.older != archive.older || v.entries != entries) _view.value = HistoryView(entries, archive.older, loaded = true)
            }
        }
    }
}
