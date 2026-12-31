package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

internal enum class BudgetLevel { NONE, NEAR, OVER }

/** One month's spending against a limit. A blank [category] is all spending. */
internal data class BudgetStatus(val category: String, val limit: Long, val spent: Long) {
    val left: Long get() = limit - spent
    val level: BudgetLevel
        get() = when {
            spent > limit -> BudgetLevel.OVER
            // At least 80%, without rounding.
            spent * 5 >= limit * 4 -> BudgetLevel.NEAR
            else -> BudgetLevel.NONE
        }
    val used: Double get() = spent.toDouble() / limit
    /** How much of the bar to fill. */
    val share: Float get() = used.coerceIn(0.0, 1.0).toFloat()
    val label: String get() = if (category.isBlank()) "All spending" else categoryLabel(category)
}

/** All spending first, then the limits that are most used up. */
internal fun budgetStatuses(snapshot: LedgerSnapshot, month: YearMonth): List<BudgetStatus> {
    if (snapshot.budgets.isEmpty()) return emptyList()
    val summary = summarize(snapshot.transactions, month)
    val spent = summary.categories.associate { it.name to it.paise }
    return snapshot.budgets.map { (name, limit) ->
        BudgetStatus(name, limit, if (name.isEmpty()) summary.spent else spent[name] ?: 0)
    }.sortedWith(compareBy<BudgetStatus> { it.category.isNotEmpty() }.thenByDescending { it.used }.thenBy { it.category })
}

/**
 * The average of up to three full months before [today] that M³ tracked from the 1st. Null if there is no such
 * month. A blank [category] is all spending.
 */
internal fun usualSpending(transactions: List<Transaction>, category: String, today: LocalDate): Long? {
    val first = transactions.minOfOrNull { it.details.time }?.let(::localDate) ?: return null
    val start = YearMonth.from(first).let { if (first.dayOfMonth == 1) it else it.plusMonths(1) }
    val months = (1L..3L).map { YearMonth.from(today).minusMonths(it) }.filter { it >= start }
    if (months.isEmpty()) return null
    return months.sumOf { month ->
        val summary = summarize(transactions, month)
        if (category.isEmpty()) summary.spent else summary.categories.firstOrNull { it.name == category }?.paise ?: 0
    } / months.size
}

internal fun budgetText(status: BudgetStatus, past: Boolean = false): String =
    if (status.level == BudgetLevel.OVER) "${inr(-status.left)} over ${inr(status.limit)}"
    else "${inr(status.left)} ${if (past) "under" else "left of"} ${inr(status.limit)}"

/** One line about the worst limit that is close or passed; null when all are fine. */
internal fun budgetWarning(statuses: List<BudgetStatus>): String? {
    val warned = statuses.filter { it.level != BudgetLevel.NONE }
    val worst = warned.maxByOrNull { it.used } ?: return null
    val line = if (worst.level == BudgetLevel.OVER) "${worst.label} is ${inr(-worst.left)} over"
        else "${worst.label}: ${budgetText(worst)}"
    return if (warned.size == 1) line else "$line, and ${warned.size - 1} more"
}

/** The words beside it say the same, so colour is never the only signal. */
@Composable
internal fun BudgetBar(status: BudgetStatus, past: Boolean, modifier: Modifier = Modifier) {
    val over = status.level == BudgetLevel.OVER
    val shape = RoundedCornerShape(3.dp)
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.padding(vertical = 3.dp).fillMaxWidth().height(6.dp).clip(shape).background(MaterialTheme.ledger.markFaint)) {
            Box(Modifier.fillMaxWidth(status.share).fillMaxHeight().clip(shape)
                .background(if (over) MaterialTheme.colorScheme.error else MaterialTheme.ledger.accent))
        }
        Text(budgetText(status, past), style = MaterialTheme.typography.bodySmall,
            color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun BudgetWarning(text: String, over: Boolean, onClick: () -> Unit) {
    val color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = color, style = MaterialTheme.typography.labelLarge)
        Icon(LedgerIcons.Right, contentDescription = null, tint = color)
    }
}

@Composable
internal fun BudgetsSheet(snapshot: LedgerSnapshot, today: LocalDate, onDismiss: () -> Unit, onSave: (Map<String, Long>) -> Unit) {
    val names = remember(snapshot) {
        val offered = snapshot.options[Direction.EXPENSE].orEmpty().map { it.name }
        val used = snapshot.transactions.filter { it.details.direction == Direction.EXPENSE }.map { it.details.category.name }
        listOf("") + (offered + used + snapshot.budgets.keys).filter(String::isNotBlank).distinct()
    }
    val usual = remember(snapshot, today) { names.associateWith { usualSpending(snapshot.transactions, it, today) } }
    var texts by rememberSaveable {
        mutableStateOf(HashMap(snapshot.budgets.mapValues { BigDecimal.valueOf(it.value, 2).stripTrailingZeros().toPlainString() }))
    }
    LedgerSheet("Monthly budgets", onDismiss) {
        Text("Leave a box empty for no limit.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (name in names) {
            val text = texts[name].orEmpty()
            Column {
                LedgerField(if (name.isEmpty()) "All spending" else categoryLabel(name), text,
                    { value -> texts = HashMap(texts).apply { put(name, value) } }, keyboard = KeyboardType.Decimal)
                if (text.isNotBlank() && parsePaise(text) == null) Text("Enter an amount above zero, like 4000.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                val about = usual[name]?.let { (it + 50) / 100 * 100 } ?: 0
                if (about > 0) Text("Usually about ${inr(about)}", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        val valid = texts.values.all { it.isBlank() || parsePaise(it) != null }
        AccentButton("Save", {
            onSave(texts.mapNotNull { (name, text) -> parsePaise(text)?.let { name to it } }.toMap())
        }, Modifier.fillMaxWidth(), valid)
    }
}
