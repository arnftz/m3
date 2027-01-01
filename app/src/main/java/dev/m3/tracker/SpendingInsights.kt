package dev.m3.tracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.YearMonth

private const val SHOWN_PAYMENTS = 3
private const val SMALL_PAYMENT = 200_00L

internal data class Payee(val key: String, val title: String, val paise: Long, val payments: Int)

/** One payment as it was made: the parts of a split are added up under their first part. */
internal data class SpentPayment(val first: Transaction, val paise: Long)

internal data class SmallPayments(val count: Int, val paise: Long)

/** What is worth saying about a month's spending. An empty or null part has too little behind it to show. */
internal data class SpendingInsights(
    val payees: List<Payee>,
    val biggest: List<SpentPayment>,
    val small: SmallPayments?,
    /** This month's spending on bills that repeat; null for other months. */
    val repeating: Long?,
)

private fun spentIn(transactions: List<Transaction>, month: YearMonth): List<Transaction> =
    transactions.filter { it.spent > 0 && YearMonth.from(localDate(it.details.time)) == month }

private fun payments(entries: List<Transaction>): List<SpentPayment> =
    entries.groupBy { it.splitOf ?: it.id }.map { (id, parts) ->
        SpentPayment(parts.firstOrNull { it.id == id } ?: parts.first(), parts.sumOf { it.spent })
    }

internal fun topPayees(transactions: List<Transaction>, month: YearMonth): List<Payee> {
    val named = spentIn(transactions, month).filter { repeatKey(it.details).isNotEmpty() }
    if (payments(named).size < 5) return emptyList()
    val payees = named.groupBy { repeatKey(it.details) }.map { (key, entries) ->
        val latest = entries.maxBy { it.details.time }
        Payee(key, latest.details.title, entries.sumOf { it.spent }, payments(entries).size)
    }
    if (payees.size < 3) return emptyList()
    return payees.sortedWith(compareByDescending<Payee> { it.paise }.thenBy { it.key }).take(SHOWN_PAYMENTS)
}

internal fun biggestPayments(transactions: List<Transaction>, month: YearMonth): List<SpentPayment> {
    val all = payments(spentIn(transactions, month))
    if (all.size < 5) return emptyList()
    return all.sortedWith(compareByDescending<SpentPayment> { it.paise }.thenByDescending { it.first.details.time })
        .take(SHOWN_PAYMENTS)
}

internal fun smallPayments(transactions: List<Transaction>, month: YearMonth): SmallPayments? {
    val all = payments(spentIn(transactions, month))
    val small = all.filter { it.paise < SMALL_PAYMENT }
    return if (all.size < 10 || small.size < 3) null else SmallPayments(small.size, small.sumOf { it.paise })
}

internal fun repeatingSpent(
    transactions: List<Transaction>, rules: List<RecurringRule>, month: YearMonth, today: LocalDate,
): Long? {
    if (month != YearMonth.from(today)) return null
    val parties = rules.filter { it.active && it.party.isNotEmpty() }.map { it.party }.toSet()
    return spentIn(transactions, month).filter { repeatKey(it.details) in parties }.sumOf { it.spent }.takeIf { it > 0 }
}

internal fun spendingInsights(snapshot: LedgerSnapshot, month: YearMonth, today: LocalDate): SpendingInsights {
    val transactions = snapshot.transactions
    return SpendingInsights(
        topPayees(transactions, month), biggestPayments(transactions, month), smallPayments(transactions, month),
        repeatingSpent(transactions, snapshot.recurring, month, today),
    )
}

internal fun LazyListScope.spendingSections(
    insights: SpendingInsights, today: LocalDate, spent: Long, onOpen: (Transaction) -> Unit,
) {
    if (insights.payees.isNotEmpty()) {
        item(key = "payeesTitle") { SectionTitle("Where it went") }
        items(insights.payees, key = { "payee:${it.key}" }) { PayeeRow(it) }
    }
    val small = insights.small
    if (small != null) item(key = "small") {
        Sentence("Small payments add up", buildAnnotatedString {
            append("${small.count} payments under ${inr(SMALL_PAYMENT)} came to ")
            bold(inr(small.paise))
            append(".")
        })
    }
    val repeating = insights.repeating
    if (repeating != null) item(key = "repeating") {
        Sentence("Repeating bills", buildAnnotatedString {
            bold(inr(repeating))
            append(" of ${inr(spent)} was bills that repeat.")
        })
    }
    if (insights.biggest.isNotEmpty()) {
        item(key = "biggestTitle") { SectionTitle("Biggest payments") }
        items(insights.biggest, key = { "biggest:${it.first.id}" }) { payment ->
            val date = dayLabel(localDate(payment.first.details.time), today)
            AmountRow(payment.first.details.title, date, payment.paise) { onOpen(payment.first) }
        }
    }
}

private fun AnnotatedString.Builder.bold(text: String) {
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text) }
}

@Composable
private fun PayeeRow(payee: Payee) {
    AmountRow(payee.title, if (payee.payments == 1) "1 payment" else "${payee.payments} payments", payee.paise, null)
}

@Composable
private fun AmountRow(title: String, detail: String, paise: Long, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .heightIn(min = 58.dp).padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Text(inr(paise), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Sentence(title: String, text: AnnotatedString) {
    Column {
        SectionTitle(title)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    }
}
