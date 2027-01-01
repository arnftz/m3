package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Money that is in the owner's accounts but has to go to [account]: a friend, or a card. */
internal data class Owed(val account: Account, val paise: Long, val since: LocalDate)

/** Cards without a starting balance are left out, as their real debt is not known. */
private fun Account.canBeOwed(): Boolean =
    !archived && (type == AccountType.DEBT || type == AccountType.CARD && openingPaise != null)

/** Everyone the owner owes today, largest first. What friends owe the owner is never taken off. */
internal fun owed(snapshot: LedgerSnapshot, today: LocalDate): List<Owed> =
    snapshot.accounts.filter { it.canBeOwed() }.mapNotNull { account ->
        val days = dailyBalances(listOf(account), snapshot.transactions, today)
        val now = days.lastOrNull()?.takeIf { it.paise < 0 } ?: return@mapNotNull null
        Owed(account, -now.paise, days.takeLastWhile { it.paise < 0 }.first().date)
    }.sortedByDescending { it.paise }

/** How much was owed at the end of each day. Days without any debt are missing. */
internal fun dailyOwed(snapshot: LedgerSnapshot, today: LocalDate): Map<LocalDate, Long> {
    val total = mutableMapOf<LocalDate, Long>()
    for (account in snapshot.accounts) if (account.canBeOwed()) {
        for (day in dailyBalances(listOf(account), snapshot.transactions, today)) {
            if (day.paise < 0) total[day.date] = (total[day.date] ?: 0) - day.paise
        }
    }
    return total
}

private fun List<Owed>.onlyFriends() = all { it.account.type == AccountType.DEBT }

/** Names one friend, and counts several, so it stays one short line. */
internal fun owedText(owed: List<Owed>, amount: String): String = when {
    !owed.onlyFriends() -> "$amount owed"
    owed.size == 1 -> "$amount is ${owed.single().account.name}’s"
    else -> "$amount for ${owed.size} people"
}

/** Splits the balance into the owner's money and everyone else's. With [swatches] it also explains the chart's colours. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OwedLine(available: Long, owed: List<Owed>, swatches: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.ledger
    val scheme = MaterialTheme.colorScheme
    val total = owed.sumOf { it.paise }
    val own = available - total
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "See who you owe", onClick = onClick).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (own < 0) {
            val verb = if (owed.onlyFriends()) "hold" else "owe"
            Text("${balanceText(-own)} short of the ${balanceText(total)} you $verb", Modifier.weight(1f),
                color = scheme.error, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
        } else FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Part(buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("${balanceText(own)} yours") }
            }, colors.ownArea.takeIf { swatches }, scheme.onSurface)
            Part(buildAnnotatedString { append(owedText(owed, balanceText(total))) },
                colors.owedArea.takeIf { swatches }, scheme.onSurfaceVariant)
        }
        Icon(LedgerIcons.Right, contentDescription = null, tint = if (own < 0) scheme.error else scheme.onSurfaceVariant)
    }
}

@Composable
private fun Part(text: AnnotatedString, swatch: Color?, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        if (swatch != null) Box(Modifier.size(12.dp).background(swatch, RoundedCornerShape(4.dp)))
        Text(text, color = color, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun OwedSheet(snapshot: LedgerSnapshot, today: LocalDate, onDismiss: () -> Unit, onOpen: (Account) -> Unit) {
    val owed = remember(snapshot, today) { owed(snapshot, today) }
    val money = remember(snapshot, today) { available(snapshot, today) }
    val scheme = MaterialTheme.colorScheme
    val total = owed.sumOf { it.paise }
    val own = money.paise - total
    LedgerSheet(if (owed.onlyFriends()) "Money you hold" else "Money you owe", onDismiss) {
        Column {
            for ((account, paise, since) in owed) {
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Open account") { onOpen(account) }
                        .heightIn(min = 60.dp).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(account.name, style = MaterialTheme.typography.titleSmall)
                        val start = since.format(DateTimeFormatter.ofPattern(
                            if (since.year == today.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH))
                        Text(if (account.type == AccountType.CARD) "card, since $start" else "since $start",
                            color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(balanceText(paise), style = MaterialTheme.typography.titleMedium)
                    Icon(LedgerIcons.Right, contentDescription = null, tint = scheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(Modifier.padding(bottom = 12.dp))
            SumRow("Money available", balanceText(money.paise), scheme.onSurfaceVariant)
            val whose = when {
                !owed.onlyFriends() -> "Owed"
                owed.size == 1 -> "Held for ${owed.single().account.name}"
                else -> "Held for ${owed.size} people"
            }
            SumRow(whose, "−${balanceText(total)}", scheme.onSurfaceVariant)
            SumRow("Yours", if (own < 0) "−${balanceText(-own)}" else balanceText(own),
                if (own < 0) scheme.error else scheme.onSurface, FontWeight.Bold)
        }
        if (owed.any { it.account.type == AccountType.DEBT }) Text(
            "To pay someone back, send it as usual and tap Friend in the popup. Their amount goes down by itself.",
            color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SumRow(label: String, amount: String, color: Color, weight: FontWeight = FontWeight.Normal) {
    val style = MaterialTheme.typography.bodyLarge.copy(fontWeight = weight)
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = color, style = style)
        Text(amount, color = color, style = style)
    }
}
