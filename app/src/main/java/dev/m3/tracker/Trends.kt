package dev.m3.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MONTHS = 12
private const val MOST_CHANGES = 5
private const val SMALLEST_CHANGE = 50_00L

/** [partial] months, the first one if records began after the 1st and the current one, don't count towards the average. */
internal data class TrendPoint(val month: YearMonth, val spent: Long, val received: Long, val partial: Boolean)

internal data class Trend(val points: List<TrendPoint>, val average: Long?, val from: LocalDate?)

internal data class SoFar(val now: Long, val before: Long)

internal data class CategoryChange(val category: String, val now: Long, val before: Long) {
    val difference: Long get() = now - before
}

private fun firstDate(transactions: List<Transaction>): LocalDate? =
    transactions.minOfOrNull { it.details.time }?.let(::localDate)

/** One point per month from the first tracked one to this one, at most [MONTHS]. A null [category] is all spending. */
internal fun trend(transactions: List<Transaction>, category: String?, today: LocalDate): Trend {
    val first = firstDate(transactions) ?: return Trend(emptyList(), null, null)
    val current = YearMonth.from(today)
    val start = maxOf(minOf(YearMonth.from(first), current), current.minusMonths(MONTHS - 1L))
    val spent = mutableMapOf<YearMonth, Long>()
    val received = mutableMapOf<YearMonth, Long>()
    for (entry in transactions) {
        val month = YearMonth.from(localDate(entry.details.time))
        if (category == null) received.merge(month, entry.received, Long::plus)
        else if (entry.details.category.name != category) continue
        spent.merge(month, entry.spent, Long::plus)
    }
    val points = generateSequence(start) { it.plusMonths(1) }.takeWhile { it <= current }.map {
        val partial = it == current || (it == YearMonth.from(first) && first.dayOfMonth > 1)
        TrendPoint(it, spent[it] ?: 0, received[it] ?: 0, partial)
    }.toList()
    val full = points.filterNot { it.partial }
    return Trend(points, if (full.isEmpty()) null else full.sumOf { it.spent } / full.size, first)
}

/** Categories with spending in the months shown, largest first. */
internal fun trendCategories(transactions: List<Transaction>, today: LocalDate): List<String> {
    val current = YearMonth.from(today)
    val start = current.minusMonths(MONTHS - 1L)
    val totals = mutableMapOf<String, Long>()
    for (entry in transactions) {
        if (entry.spent <= 0 || YearMonth.from(localDate(entry.details.time)) !in start..current) continue
        totals.merge(entry.details.category.name, entry.spent, Long::plus)
    }
    return totals.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }).map { it.key }
}

/**
 * Spending by category this month up to today, and last month up to the same day.
 * Null unless last month was tracked from its 1st, as a part of it would make this month look worse.
 */
private fun comparison(transactions: List<Transaction>, today: LocalDate): List<CategoryChange>? {
    val current = YearMonth.from(today)
    val previous = current.minusMonths(1)
    val first = firstDate(transactions)
    if (first == null || first > previous.atDay(1)) return null
    val until = previous.atDay(minOf(today.dayOfMonth, previous.lengthOfMonth()))
    val now = mutableMapOf<String, Long>()
    val before = mutableMapOf<String, Long>()
    for (entry in transactions) {
        if (entry.spent <= 0) continue
        val date = localDate(entry.details.time)
        val totals = when (date) {
            in current.atDay(1)..today -> now
            in previous.atDay(1)..until -> before
            else -> continue
        }
        totals.merge(entry.details.category.name, entry.spent, Long::plus)
    }
    return (now.keys + before.keys).map { CategoryChange(it, now[it] ?: 0, before[it] ?: 0) }
}

internal fun soFar(transactions: List<Transaction>, today: LocalDate): SoFar? =
    comparison(transactions, today)?.let { list -> SoFar(list.sumOf { it.now }, list.sumOf { it.before }) }

/** The categories that moved the most since this time last month. */
internal fun changes(transactions: List<Transaction>, today: LocalDate): List<CategoryChange>? =
    comparison(transactions, today)?.filter { abs(it.difference) >= SMALLEST_CHANGE }
        ?.sortedWith(compareByDescending<CategoryChange> { abs(it.difference) }.thenBy { it.category })
        ?.take(MOST_CHANGES)

/** To the nearest ₹100, or ₹10 for small amounts: an average is only a guide. */
internal fun rough(paise: Long): Long {
    val step = if (paise >= 1_000_00) 100_00L else 10_00L
    return (paise + step / 2) / step * step
}

/** Keep at least five slots for short histories. */
@Composable
internal fun MonthBars(
    points: List<TrendPoint>, selected: Int, description: String, label: String, onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.ledger
    val select by rememberUpdatedState(onSelect)
    val slots = points.size.coerceAtLeast(5)
    val last = points.lastIndex
    fun selectAt(x: Float, width: Int) {
        val index = (x * slots / width).toInt()
        if (index in points.indices) select(index)
    }
    val interaction = if (points.isEmpty()) Modifier else Modifier
        .pointerInput(slots, last) { detectTapGestures { selectAt(it.x, size.width) } }
        .pointerInput(slots, last) {
            detectHorizontalDragGestures { change, _ -> selectAt(change.position.x, size.width) }
        }
        .semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(selected.coerceAtLeast(0).toFloat(), 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
            setProgress { select(it.roundToInt().coerceIn(0, last)); true }
        }
    Column(Modifier.padding(top = 10.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(64.dp).then(interaction)
                .semantics {
                    contentDescription = description
                    stateDescription = label
                },
        ) {
            val slot = size.width / slots
            val width = minOf(40.dp.toPx(), slot * 0.73f)
            val most = points.maxOfOrNull { it.spent } ?: 0L
            val stub = 4.dp.toPx()
            for (index in 0 until slots) {
                val point = points.getOrNull(index)
                val height = when {
                    most == 0L -> size.height * 0.25f
                    point == null -> stub
                    else -> (size.height * point.spent / most).coerceAtLeast(stub)
                }
                val color = when {
                    point == null || point.spent <= 0 -> colors.markFaint
                    index == selected -> colors.accent
                    point.partial -> colors.markFaint
                    else -> colors.mark
                }
                drawRoundRect(color, Offset(index * slot + (slot - width) / 2, size.height - height), Size(width, height),
                    CornerRadius(minOf(5.dp.toPx(), width / 2)))
            }
        }
        Row(Modifier.padding(top = 6.dp).clearAndSetSemantics {}) {
            for (index in 0 until slots) Box(Modifier.weight(1f), Alignment.Center) {
                val point = points.getOrNull(index)
                if (point != null) FitText(shortMonth(point.month, slots),
                    MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Three letters while there is room for them, otherwise the initial. */
internal fun shortMonth(month: YearMonth, slots: Int): String =
    month.format(DateTimeFormatter.ofPattern(if (slots <= 6) "MMM" else "MMMMM", Locale.ENGLISH))
