package dev.m3.tracker

import java.time.LocalDate
import java.time.YearMonth

internal data class CategorySpending(val name: String, val paise: Long, val payments: Int)

/** One month's totals. Transfers, which include savings and money lent to friends, are neither spending nor income. */
internal data class MonthSummary(
    val month: YearMonth,
    val spent: Long,
    val received: Long,
    /** Spending for each day; index 0 is the 1st. */
    val days: List<Long>,
    /** Largest first. A blank name means the payments still need a category. */
    val categories: List<CategorySpending>,
    /** The first day of this month that M³ has records for, so empty days before then don’t lower the average. */
    val firstDay: Int = 1,
) {
    /** Null until there are enough days for an average to mean something. */
    fun averagePerDay(today: LocalDate): Long? {
        val tracked = daysTracked(today)
        return if (tracked < 14 || spent == 0L) null else spent / tracked
    }

    fun daysTracked(today: LocalDate): Int = (daysElapsed(today) - firstDay + 1).coerceAtLeast(0)

    fun daysElapsed(today: LocalDate): Int = when {
        month < YearMonth.from(today) -> month.lengthOfMonth()
        month > YearMonth.from(today) -> 0
        else -> today.dayOfMonth
    }
}

internal fun summarize(transactions: List<Transaction>, month: YearMonth): MonthSummary {
    val days = LongArray(month.lengthOfMonth())
    var received = 0L
    val spending = mutableListOf<EntryDetails>()
    for (entry in transactions) {
        val details = entry.details
        val date = localDate(details.time)
        if (YearMonth.from(date) != month) continue
        when (details.direction) {
            Direction.EXPENSE -> { days[date.dayOfMonth - 1] += details.paise; spending += details }
            Direction.INCOME -> received += details.paise
            Direction.TRANSFER -> Unit
        }
    }
    val categories = spending.groupBy { it.category.name }
        .map { (name, entries) -> CategorySpending(name, entries.sumOf { it.paise }, entries.size) }
        .sortedWith(compareByDescending<CategorySpending> { it.paise }.thenBy { it.name })
    val first = transactions.minOfOrNull { it.details.time }?.let(::localDate)
    val firstDay = if (first != null && YearMonth.from(first) == month) first.dayOfMonth else 1
    return MonthSummary(month, days.sum(), received, days.toList(), categories, firstDay)
}
