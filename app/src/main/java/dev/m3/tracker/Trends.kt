package dev.m3.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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

private fun trendLabel(name: String): String = if (name.isBlank()) "No category yet" else categoryLabel(name)

/** To the nearest ₹100, or ₹10 for small amounts: an average is only a guide. */
internal fun rough(paise: Long): Long {
    val step = if (paise >= 1_000_00) 100_00L else 10_00L
    return (paise + step / 2) / step * step
}

@Composable
private fun TrendChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected, onClick, { Text(label) },
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.ledger.accent, selectedLabelColor = MaterialTheme.ledger.onAccent,
        ),
    )
}

@Composable
internal fun TrendsSwitch(trends: Boolean, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TrendChip("Month", !trends) { onChange(false) }
        TrendChip("Trends", trends) { onChange(true) }
    }
}

@Composable
internal fun TrendsContent(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    onMonth: (YearMonth) -> Unit,
    onBack: () -> Unit,
) {
    val transactions = snapshot.transactions
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val names = remember(transactions, today) { trendCategories(transactions, today) }
    val category = filter?.takeIf { it in names }
    val trend = remember(transactions, category, today) { trend(transactions, category, today) }
    val compared = remember(transactions, today) { soFar(transactions, today) }
    val changed = remember(transactions, today) { changes(transactions, today).orEmpty() }
    var picked by rememberSaveable(month.toString()) { mutableStateOf<String?>(null) }
    val points = trend.points

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "switch") { TrendsSwitch(true) { if (!it) onBack() } }
        if (points.size < 2) {
            item(key = "empty") { EmptyNote("Trends appear once M³ has two months of payments.") }
            return@LazyColumn
        }
        val wanted = picked ?: month.toString()
        val selected = points.indexOfFirst { it.month.toString() == wanted }.let { if (it < 0) points.lastIndex else it }
        val point = points[selected]
        val name = monthName(point.month, today)
        val headline = "${inr(point.spent)} in $name"
        item(key = "bars") {
            Column {
                FitText(headline, MaterialTheme.typography.headlineLarge, Modifier.padding(top = 8.dp))
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                val from = trend.from
                if (point.partial && from != null && point.month == YearMonth.from(from) && from.dayOfMonth > 1) {
                    val date = from.format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH))
                    Text("from $date", color = muted, style = MaterialTheme.typography.bodyLarge)
                } else if (point.partial) Text("so far", color = muted, style = MaterialTheme.typography.bodyLarge)
                val usual = trend.average?.let(::rough) ?: 0
                if (usual > 0) Text("about ${inr(usual)} in a usual month", color = muted,
                    style = MaterialTheme.typography.bodyLarge)
                if (point.received > 0) Text("+${inr(point.received)} in", color = MaterialTheme.ledger.income,
                    style = MaterialTheme.typography.titleSmall)
                MonthBars(points, selected, headline) { picked = points[it].month.toString() }
            }
        }
        item(key = "chips") {
            LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { TrendChip("All", category == null) { filter = null } }
                items(names, key = { "chip:$it" }) { TrendChip(trendLabel(it), category == it) { filter = it } }
            }
        }
        item(key = "open") {
            TextButton(onClick = { onMonth(point.month); onBack() }) { Text("Open $name") }
        }
        if (compared != null) item(key = "soFar") {
            val last = monthName(YearMonth.from(today).minusMonths(1), today)
            val difference = compared.now - compared.before
            val line = when {
                difference > 0 -> "${inr(difference)} more than by this day in $last"
                difference < 0 -> "${inr(-difference)} less than by this day in $last"
                else -> "The same as by this day in $last"
            }
            Column(Modifier.padding(top = 16.dp)) {
                Text("This month so far", style = MaterialTheme.typography.titleLarge)
                Text("${inr(compared.now)} spent", style = MaterialTheme.typography.titleMedium)
                Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (changed.isNotEmpty()) {
            item(key = "changedTitle") {
                Text("What changed", Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
            }
            items(changed, key = { "change:${it.category}" }) { change ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    CategoryIcon(change.category)
                    Text(trendLabel(change.category), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text("${inr(abs(change.difference))} ${if (change.difference > 0) "more" else "less"}",
                        style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** Like Home's daily bars. Fewer than six months keep the width of six, so two bars don't fill the screen. */
@Composable
private fun MonthBars(points: List<TrendPoint>, selected: Int, label: String, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.ledger
    val select by rememberUpdatedState(onSelect)
    val slots = points.size.coerceAtLeast(6)
    val last = points.lastIndex
    fun at(x: Float, width: Int) = (x * slots / width).toInt().coerceIn(0, last)
    Column(Modifier.padding(top = 14.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(128.dp)
                .pointerInput(slots, last) { detectTapGestures { select(at(it.x, size.width)) } }
                .pointerInput(slots, last) {
                    detectHorizontalDragGestures { change, _ -> select(at(change.position.x, size.width)) }
                }
                .semantics {
                    contentDescription = "Spending by month"
                    stateDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
                    setProgress { select(it.roundToInt().coerceIn(0, last)); true }
                },
        ) {
            val slot = size.width / slots
            val gap = 6.dp.toPx()
            val width = slot - gap
            val most = points.maxOf { it.spent }.coerceAtLeast(1)
            val stub = 4.dp.toPx()
            points.forEachIndexed { index, point ->
                val height = (size.height * point.spent / most).coerceAtLeast(stub)
                val color = when {
                    index == selected -> colors.accent
                    point.partial || point.spent <= 0 -> colors.markFaint
                    else -> colors.mark
                }
                drawRoundRect(color, Offset(index * slot + gap / 2, size.height - height), Size(width, height),
                    CornerRadius(minOf(6.dp.toPx(), width / 2)))
            }
        }
        Row(Modifier.padding(top = 4.dp).clearAndSetSemantics {}) {
            for (index in 0 until slots) Box(Modifier.weight(1f), Alignment.Center) {
                val point = points.getOrNull(index)
                if (point != null) FitText(point.month.format(DateTimeFormatter.ofPattern("MMMMM", Locale.ENGLISH)),
                    MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
