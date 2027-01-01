package dev.m3.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

internal const val SHORTEST_LINE = 3

private val spendable = setOf(AccountType.CASH, AccountType.BANK, AccountType.WALLET)

/** Money that can be spent today. Cards and savings are left out. */
internal data class Available(val paise: Long, val counted: List<Account>, val uncounted: List<Account>)

internal fun BigDecimal.toPaise(): Long = movePointRight(2).longValueExact()

internal fun available(snapshot: LedgerSnapshot, today: LocalDate): Available {
    val (counted, uncounted) = snapshot.accounts.filter { !it.archived && it.type in spendable }
        .partition { it.openingPaise != null && (it.openingDate == null || it.openingDate <= today) }
    val paise = counted.sumOf { it.trackedBalance(snapshot.transactions, today).toPaise() }
    return Available(paise, counted, uncounted)
}

/** What the accounts held at the end of a day. */
internal data class DayBalance(val date: LocalDate, val paise: Long)

/** Starts at the latest opening date, because before it the sum of [accounts] is not known. */
internal fun dailyBalances(accounts: List<Account>, transactions: List<Transaction>, today: LocalDate): List<DayBalance> {
    if (accounts.isEmpty()) return emptyList()
    val start = accounts.mapNotNull { it.openingDate }.maxOrNull()
        ?: transactions.filter { entry -> accounts.any { entry.details.effectOn(it.id) != 0L } }
            .minOfOrNull { localDate(it.details.time) }?.coerceAtMost(today)
        ?: today
    if (start > today) return emptyList()
    var balance = accounts.sumOf { it.openingPaise ?: 0 }
    val changes = mutableMapOf<LocalDate, Long>()
    for (entry in transactions) {
        val date = localDate(entry.details.time)
        if (date > today) continue
        val effect = accounts.sumOf { account ->
            if (account.openingDate != null && date < account.openingDate) 0 else entry.details.effectOn(account.id)
        }
        if (date < start) balance += effect else changes[date] = (changes[date] ?: 0) + effect
    }
    return generateSequence(start) { it.plusDays(1) }.takeWhile { it <= today }.map {
        balance += changes[it] ?: 0
        DayBalance(it, balance)
    }.toList()
}

/** Entries that change no balance because no account was chosen. */
internal fun withoutAccount(transactions: List<Transaction>): List<Transaction> =
    transactions.filter { it.details.accountId == null && it.details.paise > 0 }

/** Set by the eye button. It hides balances only, never payments. */
internal val LocalBalancesHidden = compositionLocalOf { false }

@Composable
internal fun balanceText(paise: Long): String = if (LocalBalancesHidden.current) "₹••••" else inr(paise)

/**
 * The balance over one month. [forecast] continues the line, dotted. Zero is always on the axis. [owed] is the part
 * that belongs to others: a gray layer at the bottom, red where the balance no longer covers it.
 */
@Composable
internal fun BalanceLine(
    points: List<DayBalance>,
    month: YearMonth,
    modifier: Modifier = Modifier,
    forecast: List<DayBalance> = emptyList(),
    minimumDays: Int = SHORTEST_LINE,
    emptyState: String = "Waiting for more balance history.",
    chartHeight: Dp = 128.dp,
    owed: Map<LocalDate, Long> = emptyMap(),
) {
    val shown = points.filter { YearMonth.from(it.date) == month }.sortedBy { it.date }
    val ahead = forecast.filter { YearMonth.from(it.date) == month && (shown.isEmpty() || it.date > shown.last().date) }
        .sortedBy { it.date }
    val ready = shown.size >= minimumDays
    val colors = MaterialTheme.ledger
    val scheme = MaterialTheme.colorScheme
    val hidden = LocalBalancesHidden.current
    val days = month.lengthOfMonth()
    val all = shown + ahead
    val low = minOf(0L, all.minOfOrNull { it.paise } ?: 0L)
    val anyOwed = shown.any { it.date in owed }
    val high = maxOf(0L, all.maxOfOrNull { it.paise } ?: 0L, shown.maxOfOrNull { owed[it.date] ?: 0L } ?: 0L)
    val today = LocalDate.now()
    fun day(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
    val description = "Balance in ${monthName(month, today)}"
    val state = when {
        !ready -> emptyState
        hidden -> "Amounts hidden"
        else -> listOfNotNull(
            shown.firstOrNull()?.let { "${inr(it.paise)} on ${day(it.date)}" },
            shown.lastOrNull()?.takeIf { shown.size > 1 }?.let { "${inr(it.paise)} on ${day(it.date)}" },
            shown.lastOrNull()?.let { owed[it.date] }?.let { "${inr(it)} of it owed to others" },
            ahead.lastOrNull()?.let { "expected ${inr(it.paise)} on ${day(it.date)}" },
        ).joinToString(", ")
    }

    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().height(chartHeight).semantics {
                contentDescription = description
                stateDescription = state
            },
        ) {
            val slot = size.width / days
            val barWidth = slot * 0.55f
            if (!ready) {
                val height = size.height * 0.25f
                for (index in 0 until days) {
                    drawRoundRect(colors.markFaint, Offset((index + 0.5f) * slot - barWidth / 2, size.height - height),
                        Size(barWidth, height), CornerRadius(barWidth / 2))
                }
                return@Canvas
            }
            val inset = 6.dp.toPx()
            val span = (high - low).coerceAtLeast(1).toFloat()
            fun x(date: LocalDate) = inset + (size.width - 2 * inset) * (date.dayOfMonth - 1) / (days - 1)
            fun y(paise: Long) = inset + (size.height - inset - 1.dp.toPx()) * (high - paise) / span
            val zero = y(0)
            drawLine(scheme.outlineVariant, Offset(0f, zero), Offset(size.width, zero), 1.dp.toPx())
            val first = shown.first().date.dayOfMonth
            val last = (ahead.lastOrNull() ?: shown.last()).date.dayOfMonth
            val stub = 4.dp.toPx()
            for (day in 1..days) {
                if (day in first..last) continue
                drawRoundRect(colors.markFaint, Offset(x(month.atDay(day)) - barWidth / 2, size.height - stub),
                    Size(barWidth, stub), CornerRadius(barWidth / 2))
            }
            if (shown.size > 1) {
                val line = Path().apply {
                    shown.forEachIndexed { index, point ->
                        if (index == 0) moveTo(x(point.date), y(point.paise)) else lineTo(x(point.date), y(point.paise))
                    }
                }
                val area = Path().apply {
                    addPath(line)
                    lineTo(x(shown.last().date), zero)
                    lineTo(x(shown.first().date), zero)
                    close()
                }
                drawPath(area, if (anyOwed) colors.ownArea else colors.accentSoft)
                if (anyOwed) {
                    // Sloped like the balance line, so a payback never looks like a shortfall on the day between.
                    val layer = Path().apply {
                        moveTo(x(shown.first().date), zero)
                        for (point in shown) lineTo(x(point.date), y(owed[point.date] ?: 0))
                        lineTo(x(shown.last().date), zero)
                        close()
                    }
                    drawPath(layer, colors.owedArea)
                    clipPath(area, ClipOp.Difference) { drawPath(layer, scheme.error) }
                }
                drawPath(line, colors.mark, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            if (ahead.isNotEmpty()) {
                val dotted = Path().apply {
                    val from = shown.lastOrNull() ?: ahead.first()
                    moveTo(x(from.date), y(from.paise))
                    for (point in ahead) lineTo(x(point.date), y(point.paise))
                }
                drawPath(dotted, scheme.onSurfaceVariant, style = Stroke(
                    2.5.dp.toPx(), cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 6.dp.toPx())),
                ))
            }
            shown.lastOrNull()?.let {
                val center = Offset(x(it.date), y(it.paise))
                drawCircle(scheme.background, 7.dp.toPx(), center)
                drawCircle(colors.accent, 5.dp.toPx(), center)
            }
        }
        // In order of importance: a label that would cover an earlier one is left out.
        val labels = buildList {
            if (YearMonth.from(today) == month) add(today.dayOfMonth to "Today")
            for (date in listOf(month.atDay(1), month.atEndOfMonth())) {
                if (none { it.first == date.dayOfMonth }) add(date.dayOfMonth to day(date))
            }
        }
        Layout(
            content = {
                for ((_, text) in labels) Text(
                    text, color = if (text == "Today") scheme.onSurface else scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall
                        .copy(fontWeight = if (text == "Today") FontWeight.Bold else FontWeight.Medium),
                )
            },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics {},
        ) { measurables, constraints ->
            val placeables = measurables.map { it.measure(Constraints()) }
            val width = constraints.maxWidth
            val inset = 6.dp.toPx()
            val gap = 8.dp.roundToPx()
            layout(width, placeables.maxOf { it.height }) {
                val taken = mutableListOf<IntRange>()
                placeables.forEachIndexed { index, label ->
                    val center = inset + (width - 2 * inset) * (labels[index].first - 1) / (days - 1)
                    val left = (center - label.width / 2f).roundToInt().coerceIn(0, maxOf(0, width - label.width))
                    val right = left + label.width
                    if (taken.none { left < it.last + gap && right + gap > it.first }) {
                        taken += left..right
                        label.place(left, 0)
                    }
                }
            }
        }
        if (!ready) {
            Text(emptyState, Modifier.padding(top = 4.dp).clearAndSetSemantics {},
                color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
