package io.github.hexalyse.wisprcheap.core.history

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** The periods offered for the statistics, in the phone's time zone. Today counts as a day. */
enum class Period(val label: String) {
    WEEK("7 days"),
    DAYS_30("30 days"),
    MONTH("This month"),
    ALL("All time");

    /** First day included, or null without a limit. */
    fun firstDay(today: LocalDate): LocalDate? = when (this) {
        WEEK -> today.minusDays(6)
        DAYS_30 -> today.minusDays(29)
        MONTH -> today.withDayOfMonth(1)
        ALL -> null
    }

    /** The bars of the chart, oldest first: the days of the period (the whole month for [MONTH]), or months for [ALL]. */
    fun chart(today: LocalDate, wordsPerDay: Map<LocalDate, Int>, wordsPerMonth: Map<YearMonth, Int>): List<Int> {
        val first = firstDay(today)
        if (first == null) {
            val month = YearMonth.from(today)
            val oldest = wordsPerMonth.keys.minOrNull()?.takeIf { it < month } ?: month
            val count = ChronoUnit.MONTHS.between(oldest, month).coerceAtMost(MAX_MONTHS - 1L)
            return (count downTo 0L).map { wordsPerMonth[month.minusMonths(it)] ?: 0 }
        }
        val days = if (this == MONTH) today.lengthOfMonth() else ChronoUnit.DAYS.between(first, today).toInt() + 1
        return (0L until days).map { wordsPerDay[first.plusDays(it)] ?: 0 }
    }

    private companion object {
        const val MAX_MONTHS = 36
    }
}

/** The totals of a period, as shown on Home. */
data class PeriodSummary(
    val costUsd: Double,
    val words: Int,
    /** Successful dictations and commands. */
    val dictations: Int,
    /** Words per day or month, see [Period.chart]. */
    val chart: List<Int>,
)

/** The [summary] counts the cost of every recording, the [usage] table only the successful ones (as on the desktop). */
data class PeriodStats(val summary: PeriodSummary, val usage: UsageStats)

/** Adds up the entries of a period one by one, so they don't have to be in memory together. */
class PeriodTotals(private val period: Period, private val today: LocalDate, private val zone: ZoneId) {
    private val first = period.firstDay(today)
    private var costUsd = 0.0
    private var words = 0
    private var dictations = 0
    private val days = HashMap<LocalDate, Int>()
    private val months = HashMap<YearMonth, Int>()
    private var usage = UsageStats(period.label)

    fun add(e: HistoryEntry) {
        val day = Timestamps.parse(e.ts)?.atZone(zone)?.toLocalDate()
        if (first != null && (day == null || day < first)) return
        costUsd += e.costUsd.total ?: e.costUsd.transcription ?: 0.0
        words += e.words
        if (e.isSuccess) dictations++
        usage = usage.add(e)
        if (day != null) {
            days.merge(day, e.words, Int::plus)
            months.merge(YearMonth.from(day), e.words, Int::plus)
        }
    }

    fun build() = PeriodStats(PeriodSummary(costUsd, words, dictations, period.chart(today, days, months)), usage)
}
