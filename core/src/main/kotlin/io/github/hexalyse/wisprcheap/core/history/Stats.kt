package io.github.hexalyse.wisprcheap.core.history

import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** Totals for one month (local time), as shown on Home and in the desktop tray. */
data class MonthTotals(val month: String, val costUsd: Double = 0.0, val words: Int = 0, val dictations: Int = 0) {
    fun add(e: HistoryEntry): MonthTotals = copy(
        costUsd = costUsd + (e.costUsd.total ?: e.costUsd.transcription ?: 0.0),
        words = words + e.words,
        dictations = dictations + if (e.isSuccess) 1 else 0,
    )
}

/** One row of the stats table (desktop `wisprcheap stats`), over successful entries only. */
data class MonthStats(
    val month: String,
    val dictations: Int,
    val commands: Int,
    val words: Int,
    val audioMinutes: Double,
    val transcribeUsd: Double,
    val polishUsd: Double,
    val totalUsd: Double,
    /** Entries whose model had no known price (their cost counts as 0). */
    val unknownPrice: Int,
) {
    val per10kWords: Double? get() = if (words > 0) totalUsd / words * 10_000 else null
}

object Stats {
    /** "2026-09" in [zone], or null for an unparsable timestamp. */
    fun monthKey(ts: String, zone: ZoneId): String? {
        val d = Timestamps.parse(ts)?.atZone(zone) ?: return null
        return "%04d-%02d".format(d.year, d.monthValue)
    }

    fun monthTotals(entries: List<HistoryEntry>, month: String, zone: ZoneId): MonthTotals =
        entries.filter { monthKey(it.ts, zone) == month }.fold(MonthTotals(month)) { acc, e -> acc.add(e) }

    /** Newest month first. */
    fun byMonth(entries: List<HistoryEntry>, zone: ZoneId): List<MonthStats> =
        MonthlyStats(zone).also { entries.forEach(it::add) }.build()

    /** "September" for "2026-09". */
    fun monthName(month: String, locale: Locale = Locale.ENGLISH): String {
        val m = month.substringAfter('-').toIntOrNull() ?: return month
        return java.time.Month.of(m).getDisplayName(TextStyle.FULL, locale)
    }
}

/** Adds up the entries of each month one by one, so they don't have to be in memory together. */
class MonthlyStats(private val zone: ZoneId) {
    private val months = HashMap<String, MonthStats>()

    fun add(e: HistoryEntry) {
        if (!e.isSuccess) return
        val month = Stats.monthKey(e.ts, zone) ?: "unknown"
        val m = months[month] ?: MonthStats(month, 0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0)
        val c = e.costUsd
        val unknownPrice = c.transcription == null || (e.polish != null && e.polish.error == null && c.polish == null)
        months[month] = m.copy(
            dictations = m.dictations + if (e.isCommand) 0 else 1,
            commands = m.commands + if (e.isCommand) 1 else 0,
            words = m.words + e.words,
            audioMinutes = m.audioMinutes + e.durationSec / 60.0,
            transcribeUsd = m.transcribeUsd + (c.transcription ?: 0.0),
            polishUsd = m.polishUsd + (c.polish ?: 0.0),
            totalUsd = m.totalUsd + (c.total ?: c.transcription ?: 0.0),
            unknownPrice = m.unknownPrice + if (unknownPrice) 1 else 0,
        )
    }

    /** Newest month first. */
    fun build(): List<MonthStats> = months.values.sortedByDescending { it.month }
}

object Money {
    /** Home / tray: "~$0.12", or "<$0.01" for tiny non-zero amounts. */
    fun approx(usd: Double): String =
        if (usd > 0 && usd < 0.01) "<$0.01" else "~$" + "%.2f".format(Locale.ROOT, usd)

    /** Tables: "$0.0000" under $1, else "$0.00". */
    fun table(usd: Double): String =
        if (abs(usd) < 1) "$" + "%.4f".format(Locale.ROOT, usd) else "$" + "%.2f".format(Locale.ROOT, usd)

    /** Log lines: "~$0.00030". */
    fun log(usd: Double): String = "~$" + "%.5f".format(Locale.ROOT, usd)

    /** "1,234". */
    fun thousands(n: Int): String = "%,d".format(Locale.ENGLISH, n)
}
