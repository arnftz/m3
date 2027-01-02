package dev.m3.tracker

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private const val REFUND_DAYS = 180L
private const val REFUND_CHOICES = 20

/**
 * The purchases this income may be the money back for: those of the 180 days before it with something left to refund.
 * The same payee comes first, then the same amount, then anything large enough, newest first.
 */
internal fun refundCandidates(income: Transaction, transactions: List<Transaction>): List<Transaction> {
    val time = income.details.time
    val first = localDate(time).minusDays(REFUND_DAYS)
    val amount = income.details.paise
    val party = counterpartyKey(income.details.party)
    return transactions.filter {
        it.details.direction == Direction.EXPENSE && it.spent > 0 && it.details.time <= time &&
            localDate(it.details.time) >= first
    }.sortedWith(
        compareByDescending<Transaction> { party.isNotEmpty() && counterpartyKey(it.details.party) == party }
            .thenByDescending { it.spent == amount }
            .thenByDescending { it.spent >= amount }
            .thenByDescending { it.details.time }
            .thenByDescending { it.id },
    )
}

/** Sure enough to offer with one tap: the same payee and exactly what is left of the purchase. */
internal fun refundSuggestion(income: Transaction, transactions: List<Transaction>): Transaction? {
    if (income.details.direction != Direction.INCOME || income.refundOf != null) return null
    val party = counterpartyKey(income.details.party)
    if (party.isEmpty()) return null
    return refundCandidates(income, transactions).firstOrNull()
        ?.takeIf { counterpartyKey(it.details.party) == party && it.spent == income.details.paise }
}

private fun shortDate(entry: Transaction): String = dayLabel(localDate(entry.details.time), LocalDate.now())

@Composable
private fun RefundButton(text: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(text, Modifier.fillMaxWidth()) }
}

/** The refund part of a payment's details: from the money that came back, or from the purchase. */
@Composable
internal fun RefundSection(
    entry: Transaction,
    transactions: List<Transaction>,
    onFind: () -> Unit,
    onLink: (Long?) -> Unit,
    onOpen: (Transaction) -> Unit,
) {
    when (entry.details.direction) {
        Direction.INCOME -> {
            val purchase = entry.refundOf?.let { id -> transactions.firstOrNull { it.id == id } }
            if (purchase == null) {
                refundSuggestion(entry, transactions)?.let {
                    ActionStrip("Refund for ${it.details.title}, ${shortDate(it)}?", "Link", { onLink(it.id) })
                }
                RefundButton("This is a refund", onFind)
            } else {
                Text("Refund for ${purchase.details.title}, ${shortDate(purchase)}",
                    style = MaterialTheme.typography.titleSmall)
                if (entry.received > 0) Text("This is more than was left on the purchase. " +
                    "The extra ${inr(entry.received)} counts as income.", style = MaterialTheme.typography.bodySmall)
                RefundButton("Open purchase") { onOpen(purchase) }
                RefundButton("Not a refund") { onLink(null) }
            }
        }
        Direction.EXPENSE -> if (entry.refunded > 0) {
            HorizontalDivider()
            Text("${inr(entry.refunded)} of ${inr(entry.details.paise)} refunded", style = MaterialTheme.typography.titleSmall)
            for (refund in transactions.filter { it.refundOf == entry.id }) {
                RefundButton("${inr(refund.details.paise)} from ${refund.details.title}, ${shortDate(refund)}") { onOpen(refund) }
            }
        }
        Direction.TRANSFER -> Unit
    }
}

@Composable
internal fun RefundSheet(income: Transaction, snapshot: LedgerSnapshot, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    var query by rememberSaveable(income.id) { mutableStateOf("") }
    val words = query.trim()
    val found = refundCandidates(income, snapshot.transactions).filter { entry ->
        val details = entry.details
        listOf(details.title, details.party, categoryText(details.category)).any { it.contains(words, ignoreCase = true) }
    }.take(REFUND_CHOICES)
    LedgerSheet("Which purchase?", onDismiss) {
        LedgerField("Search", query, { query = it })
        if (found.isEmpty()) EmptyNote(
            if (words.isEmpty()) "No purchases in the 180 days before this." else "No matching purchases.")
        for (entry in found) {
            val detail = listOf(shortDate(entry), categoryText(entry.details.category))
                .filter(String::isNotBlank).joinToString(", ")
            PaymentRow(PaymentLine(entry), snapshot.accounts, { onPick(entry.id) }, detail)
        }
    }
}
