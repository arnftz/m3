package dev.m3.tracker

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal enum class GoalState { REACHED, ON_THE_WAY, PAST_DATE }

internal data class GoalProgress(
    /** How much of the goal is saved, from 0 to 1. */
    val share: Float,
    val left: BigDecimal,
    /** What to put aside each month. Only while there is a date still to come. */
    val monthly: BigDecimal?,
    val state: GoalState,
)

internal fun goalProgress(goal: Long, date: LocalDate?, balance: BigDecimal, today: LocalDate): GoalProgress {
    val target = BigDecimal.valueOf(goal, 2)
    val saved = balance.max(BigDecimal.ZERO)
    val left = (target - saved).max(BigDecimal.ZERO)
    val share = (saved.toFloat() / target.toFloat()).coerceIn(0f, 1f)
    val state = when {
        left.signum() == 0 -> GoalState.REACHED
        date != null && date < today -> GoalState.PAST_DATE
        else -> GoalState.ON_THE_WAY
    }
    val monthly = date?.takeIf { state == GoalState.ON_THE_WAY }?.let {
        // This month and the goal's month both count.
        val months = ChronoUnit.MONTHS.between(YearMonth.from(today), YearMonth.from(it)) + 1
        left.divide(BigDecimal.valueOf(months.coerceAtLeast(1)), 0, RoundingMode.CEILING)
    }
    return GoalProgress(share, left, monthly, state)
}

private fun goalDay(date: LocalDate, today: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH))

internal fun goalText(goal: Long, date: LocalDate?, balance: BigDecimal, today: LocalDate): String {
    val progress = goalProgress(goal, date, balance, today)
    if (progress.state == GoalState.REACHED) return "Goal of ${inr(goal)} reached"
    val saved = "${formatInr(balance.max(BigDecimal.ZERO))} of ${inr(goal)}"
    if (date == null) return saved
    if (progress.state == GoalState.PAST_DATE) return "$saved. The date you set was ${goalDay(date, today)}"
    val month = date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "MMMM" else "MMMM yyyy", Locale.ENGLISH))
    return "$saved, about ${formatInr(checkNotNull(progress.monthly))} a month to reach it by $month"
}

/** Says nothing to screen readers: the text above it already does. */
@Composable
internal fun GoalBar(share: Float) {
    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(CircleShape).background(MaterialTheme.ledger.markFaint)) {
        Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(CircleShape).background(MaterialTheme.ledger.accent))
    }
}

/** The goal part of the account editor. [date] is an ISO date, or empty for none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalFields(goal: String, onGoal: (String) -> Unit, date: String, onDate: (String) -> Unit) {
    val context = LocalContext.current
    LedgerField("Goal (optional)", goal, onGoal, keyboard = KeyboardType.Decimal)
    if (goal.isBlank()) return
    val chosen = runCatching { LocalDate.parse(date) }.getOrNull()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Reach it by", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = {
            val start = chosen ?: LocalDate.now()
            DatePickerDialog(context, { _, year, month, day -> onDate(LocalDate.of(year, month + 1, day).toString()) },
                start.year, start.monthValue - 1, start.dayOfMonth).show()
        }) { Text(chosen?.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)) ?: "Choose a date") }
        if (chosen != null) TextButton(onClick = { onDate("") }) { Text("Clear date") }
    }
}
