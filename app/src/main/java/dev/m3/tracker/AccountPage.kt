package dev.m3.tracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth

/** What moved in and out of one account in a month, in real amounts. [aside] is the part of [out] put by or lent. */
internal data class AccountFlow(val received: Long, val out: Long, val aside: Long)

internal fun accountFlow(snapshot: LedgerSnapshot, account: Account, month: YearMonth, today: LocalDate): AccountFlow {
    val aside = snapshot.accounts.filter { it.type == AccountType.SAVINGS || it.type == AccountType.DEBT }.map { it.id }.toSet()
    var received = 0L
    var out = 0L
    var moved = 0L
    for (entry in snapshot.transactions) {
        val details = entry.details
        val date = localDate(details.time)
        if (YearMonth.from(date) != month || date > today) continue
        if (account.openingDate != null && date < account.openingDate) continue
        val effect = details.effectOn(account.id)
        if (effect > 0) received += effect else out -= effect
        if (effect < 0 && details.direction == Direction.TRANSFER && account.type in checkable && details.destinationId in aside) {
            moved -= effect
        }
    }
    return AccountFlow(received, out, moved)
}

/** One account. A missing [accountId] draws nothing: the snapshot is briefly empty after a restart. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountPage(
    snapshot: LedgerSnapshot,
    accountId: Long?,
    today: LocalDate,
    onBack: () -> Unit,
    onEdit: (Account) -> Unit,
    onCheck: (Account) -> Unit,
    onSeeAll: (Account) -> Unit,
    onOpen: (Transaction) -> Unit,
) {
    val account = snapshot.accounts.firstOrNull { it.id == accountId } ?: return
    val month = YearMonth.from(today)
    val unset = account.type in checkable && account.openingPaise == null
    val balance = account.trackedBalance(snapshot.transactions, today).toPaise()
    val result = if (account.archived) null else latestCheck(account, snapshot.checks, snapshot.transactions)
    val flow = accountFlow(snapshot, account, month, today)
    val own = snapshot.transactions
        .filter { it.details.accountId == account.id || it.details.destinationId == account.id }
        .sortedByDescending { it.details.time }
    val thisMonth = own.count { YearMonth.from(localDate(it.details.time)) == month }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "top") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, Modifier.offset(x = (-12).dp)) { Icon(LedgerIcons.Left, "Back") }
                    Text(account.name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { onEdit(account) }) { Icon(LedgerIcons.Edit, "Edit account") }
                }
                FitText(
                    when {
                        unset -> "No balance yet"
                        account.type == AccountType.CARD && balance < 0 -> "${balanceText(-balance)} owed"
                        account.type == AccountType.DEBT && balance < 0 -> "You owe ${balanceText(-balance)}"
                        account.type == AccountType.DEBT && balance > 0 -> "Owes you ${balanceText(balance)}"
                        else -> balanceText(balance)
                    },
                    if (unset || account.type == AccountType.DEBT) MaterialTheme.typography.headlineLarge
                    else MaterialTheme.typography.displayMedium.copy(lineHeight = 77.sp, letterSpacing = (-2).sp),
                )
                if (result != null) Row(
                    Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                ) {
                    val color = if (result.matches) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    if (result.matches) Icon(LedgerIcons.Check, contentDescription = null, Modifier.size(16.dp), color)
                    val what = if (!result.matches && LocalBalancesHidden.current) "Doesn’t match"
                        else differenceText(account.type, result.difference)
                    Text("$what, ${checkedAgo(result.check.time, today)}", color = color,
                        style = MaterialTheme.typography.titleSmall)
                }
                BalanceLine(
                    if (unset) emptyList() else dailyBalances(listOf(account), snapshot.transactions, today),
                    month, Modifier.padding(top = 16.dp),
                    emptyState = if (unset) "Set an opening balance to see your balance history."
                    else "Waiting for more balance history.",
                    chartHeight = 140.dp,
                )
                FlowRow(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.SpaceBetween) {
                    Column(Modifier.padding(end = 24.dp)) {
                        Text("Came in", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium)
                        Text(if (flow.received > 0) "+${inr(flow.received)}" else inr(0), color = MaterialTheme.ledger.income,
                            style = MaterialTheme.typography.titleLarge)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Went out", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium)
                        Text(inr(flow.out), style = MaterialTheme.typography.titleLarge)
                    }
                }
                if (flow.aside > 0) Text("including ${inr(flow.aside)} moved to savings and friends",
                    Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                if (!account.archived && account.type in checkable) {
                    AccentButton("Check balance", { onCheck(account) },
                        Modifier.fillMaxWidth().padding(top = 18.dp).heightIn(min = 54.dp))
                }
                Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Payments", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (own.isNotEmpty()) TextButton(onClick = { onSeeAll(account) }) {
                        Text(if (thisMonth > 0) "See all $thisMonth" else "See all")
                    }
                }
                if (own.isEmpty()) EmptyNote("No payments yet.")
            }
        }
        items(own.take(4), key = { it.id }) { entry ->
            val details = entry.details
            val what = when {
                details.direction == Direction.TRANSFER -> listOf(details.accountId, details.destinationId)
                    .joinToString(" to ") { id -> snapshot.accounts.firstOrNull { it.id == id }?.name ?: "Unassigned" }
                entry.refundOf != null -> "Refund"
                else -> categoryText(details.category).ifBlank { "Needs a category" }
            }
            PaymentRow(entry, snapshot.accounts, { onOpen(entry) }, "${dayLabel(localDate(details.time), today)}, $what")
        }
    }
}
