package io.github.hexalyse.wisprcheap.core.history

import io.github.hexalyse.wisprcheap.core.sync.legacyEntryId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The history in the desktop `history.jsonl` format (one JSON object per line). The file is the reference: only the
 * recent entries stay in memory, the older ones are read again when something needs them.
 *
 * Entries recorded while "Keep a history" is off stay in memory for this session (so the month totals still move):
 * they are never written to the file nor uploaded through sync.
 *
 * Does blocking I/O and isn't thread-safe: the caller serialises the calls.
 */
class HistoryArchive(private val file: File) {
    private class Item(val entry: HistoryEntry, val persistent: Boolean)

    private var items: List<Item> = emptyList()
    private var since = ""

    /** The entries in memory, oldest first. */
    val entries: List<HistoryEntry> get() = items.map { it.entry }

    /** How many entries of the file are too old to be in memory. */
    var older = 0
        private set

    /** Reads the entries dated [since] (ISO UTC, "" = all) or later in memory. */
    fun load(since: String) {
        val loaded = mutableListOf<Item>()
        var skipped = 0
        forEachLine { line ->
            val head = Head.of(line) ?: return@forEachLine
            if (head.ts < since) skipped++ else decode(line)?.let { loaded += Item(it, persistent = true) }
        }
        items = (loaded + items.filterNot { it.persistent }).sortedBy { it.entry.ts }
        older = skipped
        this.since = since
    }

    fun add(entry: HistoryEntry, persist: Boolean) {
        if (persist) {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use {
                it.write((HistoryJson.encodeLine(entry) + "\n").toByteArray())
                it.fd.sync()
            }
        }
        items = items + Item(entry, persist)
    }

    /** Merges the entries of other devices by date, skipping the ones already there. Returns how many were added. */
    fun addAll(incoming: List<HistoryEntry>, persist: Boolean): Int {
        if (incoming.isEmpty()) return 0
        val known = ids()
        items.mapNotNullTo(known) { it.entry.id }
        val added = incoming.filter { it.id?.let(known::add) ?: true }.sortedBy { it.ts }
        if (added.isEmpty()) return 0
        if (persist) rewrite { writeMerged(it, added) }
        val (old, recent) = added.partition { persist && it.ts < since }
        older += old.size
        items = (items + recent.map { Item(it, persist) }).sortedBy { it.entry.ts }
        return added.size
    }

    /** Deletes an entry that is in memory. Returns whether it was in the file, or null if it isn't there anymore. */
    fun delete(entry: HistoryEntry): Boolean? {
        val item = items.firstOrNull { it.entry == entry } ?: return null
        if (item.persistent) {
            rewrite { out ->
                var found = false
                forEachLine { line ->
                    if (!found && Head.of(line)?.let { it.ts == entry.ts && it.id == entry.id } == true) found = true else out.line(line)
                }
            }
        }
        items = items - item
        return item.persistent
    }

    class Cleared(val persisted: List<HistoryEntry>, val sessionOnly: List<HistoryEntry>)

    fun clear(): Cleared {
        val persisted = mutableListOf<HistoryEntry>()
        forEachLine { line -> decode(line)?.let { persisted += it } }
        if (file.exists()) rewrite { }
        val cleared = Cleared(persisted, items.filterNot { it.persistent }.map { it.entry })
        items = emptyList()
        older = 0
        return cleared
    }

    /** Ids of the entries in the file. */
    fun ids(): MutableSet<String> {
        val ids = HashSet<String>()
        forEachLine { line -> Head.of(line)?.id?.let(ids::add) }
        return ids
    }

    /** The entries of the file recorded by [device] (or before sync was set up) whose sync id is not in [skip]. */
    fun own(device: String, skip: Set<String>): List<HistoryEntry> {
        val own = mutableListOf<HistoryEntry>()
        forEachLine { line ->
            val head = Head.of(line) ?: return@forEachLine
            if (head.device != null && head.device != device) return@forEachLine
            if ((head.id ?: legacyEntryId(device, head.ts)) !in skip) decode(line)?.let { own += it }
        }
        return own
    }

    /** Statistics of every month, newest first. */
    fun byMonth(zone: ZoneId): List<UsageStats> {
        val months = MonthlyStats(zone)
        forEachLine { line -> decode(line)?.let(months::add) }
        items.forEach { if (!it.persistent) months.add(it.entry) }
        return months.build()
    }

    /** Statistics of a [period], over the entries that [include] accepts. */
    fun stats(period: Period, today: LocalDate, zone: ZoneId, include: (HistoryEntry) -> Boolean = { true }): PeriodStats {
        val totals = PeriodTotals(period, today, zone)
        val since = period.firstDay(today)?.let { Timestamps.iso(it.atStartOfDay(zone).toInstant()) }
        forEachLine { line ->
            if (since == null || Head.of(line).let { it != null && it.ts >= since }) decode(line)?.takeIf(include)?.let(totals::add)
        }
        items.forEach { if (!it.persistent && include(it.entry)) totals.add(it.entry) }
        return totals.build()
    }

    /** Writes all the entries, in the same format. */
    fun export(out: OutputStream) {
        val writer = out.bufferedWriter()
        writeMerged(writer, items.filterNot { it.persistent }.map { it.entry })
        writer.flush()
    }

    /** The file with [added] (sorted) inserted by date. */
    private fun writeMerged(out: Writer, added: List<HistoryEntry>) {
        val queue = ArrayDeque(added)
        forEachLine { line ->
            val ts = Head.of(line)?.ts
            while (ts != null && queue.isNotEmpty() && queue.first().ts < ts) out.line(HistoryJson.encodeLine(queue.removeFirst()))
            out.line(line)
        }
        queue.forEach { out.line(HistoryJson.encodeLine(it)) }
    }

    private fun Writer.line(line: String) {
        write(line)
        write("\n")
    }

    /** Replaces the file at once: an interrupted write leaves the old one. */
    private fun rewrite(write: (Writer) -> Unit) {
        file.parentFile?.mkdirs()
        val new = File(file.path + ".new")
        try {
            FileOutputStream(new).use { out ->
                val writer = out.bufferedWriter()
                write(writer)
                writer.flush()
                out.fd.sync()
            }
            Files.move(new.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            new.delete()
            throw e
        }
    }

    private fun forEachLine(action: (String) -> Unit) {
        if (file.exists()) file.bufferedReader().useLines { lines -> lines.forEach { if (it.isNotBlank()) action(it) } }
    }

    /** The first fields of a line, read without parsing all of it. */
    private class Head(val ts: String, val id: String?, val device: String?) {
        companion object {
            private val START = Regex("""^\{"ts":"([^"\\]*)"(?:,"id":"([^"\\]*)")?(?:,"device":"([^"\\]*)")?,""")

            fun of(line: String): Head? {
                val m = START.find(line)
                val id = m?.groups?.get(2)?.value
                val device = m?.groups?.get(3)?.value
                // Quotes are escaped inside texts, so these can only be keys: written in another order, parse the line.
                if (m == null || (id == null && "\"id\":" in line) || (device == null && "\"device\":" in line)) {
                    return decode(line)?.let { Head(it.ts, it.id, it.device) }
                }
                return Head(m.groupValues[1], id, device)
            }
        }
    }

    companion object {
        /** What the app shows at once: the last 30 days, and the whole current month for its totals. */
        fun recentSince(now: Instant, zone: ZoneId): String {
            val month = now.atZone(zone).toLocalDate().withDayOfMonth(1).atStartOfDay(zone).toInstant()
            return Timestamps.iso(minOf(month, now - Duration.ofDays(30)))
        }

        private fun decode(line: String): HistoryEntry? =
            runCatching { HistoryJson.decode(Json.parseToJsonElement(line).jsonObject) }.getOrNull()
    }
}
