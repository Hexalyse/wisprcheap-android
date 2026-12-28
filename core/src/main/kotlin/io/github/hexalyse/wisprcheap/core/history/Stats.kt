package io.github.hexalyse.wisprcheap.core.history

import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

/** One row of the stats table (desktop `wisprcheap stats`), over successful entries only. */
data class UsageStats(
    /** A month ("2026-09"), or the name of a period. */
    val label: String,
    val dictations: Int = 0,
    val commands: Int = 0,
    val words: Int = 0,
    val audioMinutes: Double = 0.0,
    val transcribeUsd: Double = 0.0,
    val polishUsd: Double = 0.0,
    val totalUsd: Double = 0.0,
    /** Entries whose model had no known price (their cost counts as 0). */
    val unknownPrice: Int = 0,
) {
    val per10kWords: Double? get() = if (words > 0) totalUsd / words * 10_000 else null

    fun add(e: HistoryEntry): UsageStats {
        if (!e.isSuccess) return this
        val c = e.costUsd
        val noPrice = c.transcription == null || (e.polish != null && e.polish.error == null && c.polish == null)
        return copy(
            dictations = dictations + if (e.isCommand) 0 else 1,
            commands = commands + if (e.isCommand) 1 else 0,
            words = words + e.words,
            audioMinutes = audioMinutes + e.durationSec / 60.0,
            transcribeUsd = transcribeUsd + (c.transcription ?: 0.0),
            polishUsd = polishUsd + (c.polish ?: 0.0),
            totalUsd = totalUsd + (c.total ?: c.transcription ?: 0.0),
            unknownPrice = unknownPrice + if (noPrice) 1 else 0,
        )
    }
}

object Stats {
    /** "2026-09" in [zone], or null for an unparsable timestamp. */
    fun monthKey(ts: String, zone: ZoneId): String? {
        val d = Timestamps.parse(ts)?.atZone(zone) ?: return null
        return "%04d-%02d".format(d.year, d.monthValue)
    }

    /** Newest month first. */
    fun byMonth(entries: List<HistoryEntry>, zone: ZoneId): List<UsageStats> =
        MonthlyStats(zone).also { entries.forEach(it::add) }.build()

    /** "September" for "2026-09". */
    fun monthName(month: String, locale: Locale = Locale.ENGLISH): String {
        val m = month.substringAfter('-').toIntOrNull() ?: return month
        return java.time.Month.of(m).getDisplayName(TextStyle.FULL, locale)
    }
}

/** Adds up the entries of each month one by one, so they don't have to be in memory together. */
class MonthlyStats(private val zone: ZoneId) {
    private val months = HashMap<String, UsageStats>()

    fun add(e: HistoryEntry) {
        if (!e.isSuccess) return
        val month = Stats.monthKey(e.ts, zone) ?: "unknown"
        months[month] = (months[month] ?: UsageStats(month)).add(e)
    }

    /** Newest month first. */
    fun build(): List<UsageStats> = months.values.sortedByDescending { it.label }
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
