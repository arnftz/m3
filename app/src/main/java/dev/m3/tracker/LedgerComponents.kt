package dev.m3.tracker

import android.icu.text.NumberFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun formatInr(amount: BigDecimal): String =
    NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).apply {
        minimumFractionDigits = if (amount.stripTrailingZeros().scale() <= 0) 0 else 2
        maximumFractionDigits = 2
    }.format(amount)

internal fun signedAmount(entry: EntryDetails): String {
    val sign = when (entry.direction) {
        Direction.INCOME -> "+"
        Direction.EXPENSE -> "−"
        Direction.TRANSFER -> ""
    }
    return sign + formatInr(BigDecimal.valueOf(entry.paise, 2))
}

internal fun inr(paise: Long): String = formatInr(BigDecimal.valueOf(paise, 2))

/** On screen only money coming in carries a sign; spending is the normal case. */
internal fun amountText(entry: EntryDetails): String =
    if (entry.direction == Direction.EXPENSE) inr(entry.paise) else signedAmount(entry)

internal fun categoryText(category: Category): String =
    listOf(category.name, category.subcategory).map(::categoryLabel).filter(String::isNotBlank).joinToString(", ")

internal fun expenseTotal(entries: List<Transaction>): Long = entries.sumOf { it.spent }

internal fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "EEE d MMM" else "d MMM yyyy", Locale.ENGLISH))
}

internal fun monthName(month: YearMonth, today: LocalDate): String =
    month.format(DateTimeFormatter.ofPattern(if (month.year == today.year) "MMMM" else "MMMM yyyy", Locale.ENGLISH))

/** One line that shrinks until it fits, for large totals and large font settings. */
@Composable
internal fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        var fitted = style
        while (fitted.fontSize.value > 8 &&
            measurer.measure(text, fitted, softWrap = false, maxLines = 1).size.width > constraints.maxWidth
        ) {
            fitted = fitted.copy(fontSize = fitted.fontSize * 0.92f, lineHeight = fitted.lineHeight * 0.92f,
                letterSpacing = fitted.letterSpacing * 0.92f)
        }
        Text(text, style = fitted, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun AccentButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick, modifier.heightIn(min = 48.dp), enabled, RoundedCornerShape(14.dp),
        ButtonDefaults.buttonColors(MaterialTheme.ledger.accent, MaterialTheme.ledger.onAccent),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
internal fun ActionStrip(title: String, action: String, onClick: () -> Unit, modifier: Modifier = Modifier, detail: String? = null) {
    Surface(
        modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.ledger.accentSoft, contentColor = MaterialTheme.ledger.onAccentSoft,
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            AccentButton(action, onClick)
        }
    }
}

/** Null when nothing needs attention. */
internal fun reviewText(transactions: List<Transaction>): String? {
    val pending = transactions.filter { it.needsReview }
    if (pending.isEmpty()) return null
    val what = when {
        pending.none { it.needsAccount } -> "a category"
        pending.none { it.needsCategory } -> "an account"
        else -> "review"
    }
    return if (pending.size == 1) "1 payment needs $what" else "${pending.size} payments need $what"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MonthSwitcher(month: YearMonth, today: LocalDate, onMonth: (YearMonth) -> Unit, modifier: Modifier = Modifier) {
    val current = YearMonth.from(today)
    // The arrow sits inside a larger touch target, so the row moves out to line it up with the text below.
    FlowRow(modifier.offset(x = (-12).dp)) {
        IconButton(onClick = { onMonth(month.minusMonths(1)) }, Modifier.align(Alignment.CenterVertically)) {
            Icon(LedgerIcons.Left, "Previous month")
        }
        Text(monthName(month, today), Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleLarge)
        IconButton(
            onClick = { onMonth(month.plusMonths(1)) }, Modifier.align(Alignment.CenterVertically), enabled = month < current,
        ) { Icon(LedgerIcons.Right, "Next month") }
        if (month != current) TextButton(onClick = { onMonth(current) }, Modifier.align(Alignment.CenterVertically)) {
            Text("This month")
        }
    }
}

@Composable
internal fun DayHeading(label: String, total: Long, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 2.dp), Arrangement.SpaceBetween) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Text(label, Modifier.weight(1f), color = color, style = MaterialTheme.typography.labelMedium)
        if (total > 0) Text(inr(total), color = color, style = MaterialTheme.typography.labelMedium)
    }
}

private fun subtitle(entry: Transaction, accounts: List<Account>): String {
    val details = entry.details
    fun account(id: Long?) = accounts.firstOrNull { it.id == id }?.name ?: "Unassigned"
    return when {
        details.direction == Direction.TRANSFER -> "${account(details.accountId)} to ${account(details.destinationId)}"
        entry.needsAccount && entry.needsCategory -> "Needs a category and an account"
        entry.needsAccount -> "Needs an account"
        entry.needsCategory -> "Needs a category"
        entry.refundOf != null -> "Refund"
        else -> categoryText(details.category)
    }
}

@Composable
internal fun PaymentRow(entry: Transaction, accounts: List<Account>, onClick: () -> Unit, detail: String? = null) {
    val details = entry.details
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            details.direction == Direction.TRANSFER -> Icon(LedgerIcons.Transfer, contentDescription = null)
            details.direction == Direction.INCOME && details.category.name.isBlank() ->
                Icon(LedgerIcons.Income, contentDescription = null)
            else -> CategoryIcon(details.category.name)
        }
        Column(Modifier.weight(1f)) {
            Text(details.title, style = MaterialTheme.typography.titleSmall)
            val refunded = if (entry.refunded > 0) ", ${inr(entry.refunded)} refunded" else ""
            Text((detail ?: subtitle(entry, accounts)) + refunded, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Text(
            amountText(details), style = MaterialTheme.typography.titleMedium,
            color = if (details.direction == Direction.INCOME) MaterialTheme.ledger.income else Color.Unspecified,
        )
    }
}

@Composable
internal fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge)
}
