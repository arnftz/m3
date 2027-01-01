package dev.m3.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt

private const val BALANCE_DAYS = 7

internal data class IncomeSource(val label: String, val paise: Long)

/** The month's money in by where it came from, largest first. What isn't really a category gets its own name. */
internal fun incomeSources(transactions: List<Transaction>, month: YearMonth): List<IncomeSource> =
    transactions.filter { it.received > 0 && YearMonth.from(localDate(it.details.time)) == month }
        .groupBy {
            when {
                it.details.note == "Balance adjustment" -> "Balance adjustment"
                // Only what is left over after the purchase was paid back counts as received.
                it.refundOf != null -> "Extra from refunds"
                it.details.category.name.isBlank() -> "No category yet"
                else -> categoryLabel(it.details.category.name)
            }
        }
        .map { (label, entries) -> IncomeSource(label, entries.sumOf { it.received }) }
        .sortedWith(compareByDescending<IncomeSource> { it.paise }.thenBy { it.label })

/** The Cash flow view of Insights; [header] is the view chips. */
@Composable
internal fun CashFlowContent(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    onMonth: (YearMonth) -> Unit,
    header: @Composable () -> Unit,
) {
    val flow = remember(snapshot, month) { monthFlow(snapshot, month) }
    val points = remember(snapshot, today) { trend(snapshot.transactions, null, today).points }
    val sources = remember(snapshot, month) { incomeSources(snapshot.transactions, month) }
    val counted = remember(snapshot, today) { available(snapshot, today).counted }
    val balances = remember(snapshot, counted, today) { dailyBalances(counted, snapshot.transactions, today) }
    val inMonth = balances.filter { YearMonth.from(it.date) == month }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp)) {
        item(key = "views") { header() }
        item(key = "total") {
            Column {
                MonthSwitcher(month, today, onMonth)
                FitText(
                    if (flow.left >= 0) "${inr(flow.left)} left over" else "${inr(-flow.left)} more out than in",
                    MaterialTheme.typography.headlineLarge.copy(lineHeight = 44.sp),
                )
                val soFar = if (month == YearMonth.from(today)) " so far" else ""
                Text("${inr(flow.received)} in, ${inr(flow.spent)} out$soFar",
                    Modifier.padding(top = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp))
            }
        }
        item(key = "bars") {
            FlowBars(points, month, today, onMonth)
        }
        item(key = "sources") {
            Column {
                SectionTitle("Where it came from")
                if (sources.isEmpty()) {
                    EmptyNote("No income recorded this month.")
                    repeat(3) { IncomeBar(null, Modifier.padding(vertical = 4.dp)) }
                } else {
                    val total = sources.sumOf { it.paise }
                    for (source in sources) SourceRow(source, total)
                }
            }
        }
        if (flow.saved != 0L || flow.lent != 0L) item(key = "aside") {
            Column {
                SectionTitle("Put aside")
                if (flow.saved != 0L) {
                    val share = if (flow.saved > 0 && flow.received > 0) {
                        "${(flow.saved * 100 + flow.received / 2) / flow.received}% of what came in"
                    } else null
                    AsideRow(LedgerIcons.Savings, if (flow.saved > 0) "To savings" else "Taken out of savings",
                        abs(flow.saved), share)
                }
                if (flow.lent != 0L) AsideRow(LedgerIcons.People,
                    if (flow.lent > 0) "Lent to friends" else "Paid back by friends", abs(flow.lent), null)
            }
        }
        item(key = "balance") {
            val name = monthName(month, today)
            val emptyState = if (counted.isEmpty()) "Set an opening balance to see your balance history."
                else "The balance line needs $BALANCE_DAYS days of balances in $name."
            Column {
                BalanceTitle("Your balance in $name", inMonth.lastOrNull()?.let { balanceText(it.paise) })
                BalanceLine(inMonth, month, Modifier.padding(top = 8.dp), minimumDays = BALANCE_DAYS,
                    emptyState = emptyState, chartHeight = 120.dp)
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Box(Modifier.padding(top = 26.dp).heightIn(min = 32.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = MaterialTheme.typography.titleLarge)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BalanceTitle(title: String, amount: String?) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 26.dp).heightIn(min = 32.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleLarge)
        if (amount != null) Text(amount, Modifier.align(Alignment.CenterVertically),
            style = MaterialTheme.typography.titleMedium)
    }
}

/** In above the line and out below it, on one scale. Position and the key tell them apart, not only colour. */
@Composable
private fun FlowBars(points: List<TrendPoint>, month: YearMonth, today: LocalDate, onMonth: (YearMonth) -> Unit) {
    val colors = MaterialTheme.ledger
    val shade = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    val choose by rememberUpdatedState(onMonth)
    val selected = points.indexOfFirst { it.month == month }
    val slots = points.size.coerceAtLeast(5)
    val last = points.lastIndex
    val spoken = points.getOrNull(selected)
        ?.let { "${monthName(it.month, today)}: ${inr(it.received)} in, ${inr(it.spent)} out" }
        ?: if (points.isEmpty()) "No payments recorded yet." else "No month selected"
    val interaction = if (points.isEmpty()) Modifier else Modifier
        .pointerInput(points, slots) {
            detectTapGestures {
                points.getOrNull((it.x * slots / size.width).toInt())?.let { point -> choose(point.month) }
            }
        }
        .semantics {
            progressBarRangeInfo = ProgressBarRangeInfo(
                selected.coerceAtLeast(0).toFloat(), 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
            setProgress {
                choose(points[it.roundToInt().coerceIn(0, last)].month)
                true
            }
        }
    Column(Modifier.padding(top = 18.dp)) {
        Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Key("In", colors.accent)
            Key("Out", colors.mark)
        }
        Canvas(
            Modifier.fillMaxWidth().padding(top = 10.dp).height(206.dp).then(interaction)
                .semantics {
                    contentDescription = "Money in and out by month"
                    stateDescription = spoken
                },
        ) {
            val slot = size.width / slots
            val width = minOf(40.dp.toPx(), slot * 0.7f)
            val gap = 1.5.dp.toPx()
            val axis = size.height / 2 - gap
            val maxBar = axis - gap - 8.dp.toPx()
            val most = points.maxOfOrNull { maxOf(it.received, it.spent) } ?: 0L
            val scale = maxBar / most.coerceAtLeast(1)
            val stub = if (most > 0) 4.dp.toPx() else size.height * 0.13f
            val corner = CornerRadius(minOf(5.dp.toPx(), width / 2))
            val highlightInset = minOf(2.dp.toPx(), slot * 0.1f)
            if (selected >= 0) drawRoundRect(shade, Offset(selected * slot + highlightInset, 0f),
                Size(slot - 2 * highlightInset, size.height), CornerRadius(12.dp.toPx()))
            for (index in 0 until slots) {
                val point = points.getOrNull(index)
                val left = index * slot + (slot - width) / 2
                val up = (point?.received ?: 0L) * scale
                val down = (point?.spent ?: 0L) * scale
                if (point == null || most == 0L) {
                    drawRoundRect(colors.markFaint, Offset(left, axis - gap - stub), Size(width, stub), corner)
                    drawRoundRect(colors.markFaint, Offset(left, axis + gap), Size(width, stub), corner)
                }
                if (up > 0) drawRoundRect(colors.accent, Offset(left, axis - gap - up), Size(width, up), corner)
                if (down > 0) drawRoundRect(colors.mark, Offset(left, axis + gap), Size(width, down), corner)
            }
        }
        Row(Modifier.padding(top = 6.dp).clearAndSetSemantics {}) {
            for (index in 0 until slots) Box(Modifier.weight(1f), Alignment.Center) {
                val point = points.getOrNull(index)
                if (point != null) {
                    val style = MaterialTheme.typography.labelMedium
                    FitText(shortMonth(point.month, slots),
                        if (index == selected) style.copy(fontWeight = FontWeight.Bold) else style,
                        color = if (index == selected) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Key(label: String, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(RoundedCornerShape(4.dp)).background(color))
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SourceRow(source: IncomeSource, total: Long) {
    Column(Modifier.padding(top = 14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(source.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(inr(source.paise), style = MaterialTheme.typography.titleMedium)
        }
        IncomeBar(source.paise.toFloat() / total, Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun IncomeBar(share: Float?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(4.dp)
    Box(modifier.fillMaxWidth().height(8.dp).clip(shape).background(MaterialTheme.ledger.markFaint)) {
        if (share != null) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(shape).background(MaterialTheme.ledger.accent))
        }
    }
}

@Composable
private fun AsideRow(icon: ImageVector, title: String, paise: Long, detail: String?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Text(inr(paise), style = MaterialTheme.typography.titleMedium)
    }
}
