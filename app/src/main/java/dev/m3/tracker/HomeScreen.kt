package dev.m3.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.ProgressBarRangeInfo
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
import kotlin.math.roundToInt

internal class SetupStep(val title: String, val detail: String, val action: String, val run: () -> Unit)

private const val RECENT = 20

@Composable
internal fun HomeScreen(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    setup: SetupStep?,
    onMonth: (YearMonth) -> Unit,
    onScan: () -> Unit,
    onSearch: () -> Unit,
    onSort: () -> Unit,
    onOpen: (Transaction) -> Unit,
    onAllPayments: () -> Unit,
    onBudgets: () -> Unit = {},
    onRecurring: () -> Unit = {},
    onRemind: (RepeatSuggestion) -> Unit = {},
    onDeclineRepeat: (RepeatSuggestion) -> Unit = {},
) {
    val transactions = snapshot.transactions
    val summary = remember(transactions, month) { summarize(transactions, month) }
    val entries = remember(transactions, month) { transactions.filter { YearMonth.from(localDate(it.details.time)) == month } }
    val recent = remember(entries) { entries.take(RECENT).groupBy { localDate(it.details.time) } }
    val review = remember(transactions) { reviewText(transactions) }
    // Only this month can still be acted on.
    val budgets = remember(snapshot, month, today) {
        if (month == YearMonth.from(today)) budgetStatuses(snapshot, month) else emptyList()
    }
    var picked by rememberSaveable(month.toString()) { mutableStateOf<Int?>(null) }
    val elapsed = summary.daysElapsed(today).coerceAtLeast(1)
    val selected = (picked ?: if (month == YearMonth.from(today)) today.dayOfMonth
        else summary.days.indexOfLast { it > 0 }.let { if (it < 0) elapsed else it + 1 }).coerceIn(1, elapsed)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "top") {
            Column {
                Row {
                    MonthSwitcher(month, today, onMonth, Modifier.weight(1f))
                    IconButton(onClick = onScan) { Icon(LedgerIcons.Scan, "Scan and pay") }
                    IconButton(onClick = onSearch) { Icon(LedgerIcons.Search, "Search payments") }
                }
                FitText(inr(summary.spent), MaterialTheme.typography.displayLarge)
                Text(spentLine(summary, today), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge)
                if (summary.received > 0) Text("+${inr(summary.received)} in", color = MaterialTheme.ledger.income,
                    style = MaterialTheme.typography.titleSmall)
                val date = month.atDay(selected)
                val on = if (date == today) "today"
                    else "on " + date.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
                if (summary.spent > 0) DailyBars(summary.days, elapsed, selected, "${inr(summary.days[selected - 1])} $on") { picked = it }
                budgetWarning(budgets)?.let { line ->
                    BudgetWarning(line, budgets.any { it.level == BudgetLevel.OVER }, onBudgets)
                }
                if (setup != null) ActionStrip(setup.title, setup.action, setup.run, Modifier.padding(top = 16.dp), setup.detail)
                if (review != null) ActionStrip(review, "Sort", onSort, Modifier.padding(top = 16.dp))
                ComingUp(snapshot, today, onRecurring, onRemind, onDeclineRepeat,
                    suggest = setup == null && review == null)
            }
        }
        if (entries.isEmpty()) item(key = "empty") {
            EmptyNote(if (month == YearMonth.from(today)) "No payments yet this month. Kotak UPI payments appear here on their own, or tap the add button."
                else "No payments in ${monthName(month, today)}.")
        }
        recent.forEach { (date, dayEntries) ->
            item(key = date.toString()) { DayHeading(dayLabel(date, today), summary.days[date.dayOfMonth - 1]) }
            items(dayEntries, key = { it.id }) { PaymentRow(it, snapshot.accounts, { onOpen(it) }) }
        }
        if (entries.size > RECENT) item(key = "all") {
            TextButton(onClick = onAllPayments, Modifier.fillMaxWidth()) { Text("See all ${entries.size} payments") }
        }
        item(key = "recurring") { RepeatingLink(snapshot, today, onRecurring) }
    }
}

private fun spentLine(summary: MonthSummary, today: LocalDate): String {
    if (summary.spent == 0L) return "Nothing spent"
    val days = summary.daysTracked(today)
    val line = if (days == 1) "spent in 1 day" else "spent in $days days"
    val average = summary.averagePerDay(today) ?: return line
    return "$line, about ${inr((average + 50) / 100 * 100)} a day"
}

@Composable
private fun DailyBars(days: List<Long>, elapsed: Int, selected: Int, label: String, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.ledger
    val select by rememberUpdatedState(onSelect)
    Column(Modifier.padding(top = 14.dp)) {
        Text(label, Modifier.layout { measurable, constraints ->
            val text = measurable.measure(constraints.copy(minWidth = 0))
            val center = constraints.maxWidth * (selected - 0.5f) / days.size
            val x = (center - text.width / 2).roundToInt().coerceIn(0, (constraints.maxWidth - text.width).coerceAtLeast(0))
            layout(constraints.maxWidth, text.height) { text.place(x, 0) }
        }, style = MaterialTheme.typography.labelLarge)
        Canvas(
            Modifier.padding(top = 8.dp).fillMaxWidth().height(128.dp)
                .pointerInput(days.size, elapsed) {
                    detectTapGestures { select((it.x * days.size / size.width).toInt().plus(1).coerceIn(1, elapsed)) }
                }
                .pointerInput(days.size, elapsed) {
                    detectHorizontalDragGestures { change, _ ->
                        select((change.position.x * days.size / size.width).toInt().plus(1).coerceIn(1, elapsed))
                    }
                }
                .semantics {
                    contentDescription = "Spending by day"
                    stateDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 1f..elapsed.toFloat(), (elapsed - 2).coerceAtLeast(0))
                    setProgress { select(it.roundToInt().coerceIn(1, elapsed)); true }
                },
        ) {
            val gap = 3.dp.toPx()
            val width = (size.width - gap * (days.size - 1)) / days.size
            val most = days.max().coerceAtLeast(1)
            val stub = 4.dp.toPx()
            days.forEachIndexed { index, paise ->
                val height = (size.height * paise / most).coerceAtLeast(stub)
                val color = when {
                    index + 1 == selected -> colors.accent
                    index < elapsed && paise > 0 -> colors.mark
                    else -> colors.markFaint
                }
                drawRoundRect(color, Offset(index * (width + gap), size.height - height), Size(width, height),
                    CornerRadius(minOf(3.dp.toPx(), width / 2)))
            }
        }
    }
}
