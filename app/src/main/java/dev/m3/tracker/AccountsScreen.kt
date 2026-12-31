package dev.m3.tracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate

private val spendable = setOf(AccountType.CASH, AccountType.BANK, AccountType.WALLET)

@Composable
internal fun AccountsScreen(
    ledger: Ledger,
    snapshot: LedgerSnapshot,
    today: LocalDate,
    onCheck: (Account) -> Unit,
    onNew: () -> Unit,
    onEdit: (Account) -> Unit,
    onImport: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val balances = remember(snapshot) { snapshot.accounts.associate { it.id to it.trackedBalance(snapshot.transactions) } }
    val (archived, active) = snapshot.accounts.partition { it.archived }
    val liquid = active.filter { it.type in spendable }
    val (counted, uncounted) = liquid.partition { it.openingPaise != null }
    val groups = listOf(
        "Accounts" to active.filter { it.type in checkable },
        "Savings" to active.filter { it.type == AccountType.SAVINGS },
        "Friends" to active.filter { it.type == AccountType.DEBT },
        "Archived" to archived,
    )

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp)) {
        item(key = "total") {
            Column {
                Text("Money available", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge)
                if (counted.isNotEmpty()) {
                    FitText(formatInr(counted.fold(BigDecimal.ZERO) { sum, it -> sum + balances.getValue(it.id) }),
                        MaterialTheme.typography.displayMedium)
                    if (uncounted.isNotEmpty()) Text(
                        "Not counted: ${uncounted.joinToString(", ") { it.name }}. ${if (uncounted.size == 1) "Set its balance to include it." else "Set their balances to include them."}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else Text(
                    if (liquid.isEmpty()) "Add a cash, bank or wallet account to see what you have."
                    else "Set a balance on an account to see what you have.",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
        }
        for ((title, accounts) in groups) if (accounts.isNotEmpty()) {
            item(key = title) {
                Text(title, Modifier.padding(top = 22.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
            }
            items(accounts, key = { it.id }) {
                val result = if (it.type in checkable && !it.archived) {
                    latestCheck(it, snapshot.checks, snapshot.transactions)
                } else null
                AccountRow(it, balances.getValue(it.id), result, today, onCheck = { onCheck(it) }) { onEdit(it) }
            }
        }
        item(key = "actions") {
            Column(Modifier.padding(top = 20.dp), Arrangement.spacedBy(8.dp)) {
                AccentButton("New account", onNew, Modifier.fillMaxWidth())
                TextButton(onClick = onImport, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Import history file") }
                WidgetSection()
                AppAlertsSection()
                BackupSection(ledger, onMessage)
            }
        }
    }
}

@Composable
private fun AccountRow(
    account: Account, balance: BigDecimal, result: CheckResult?, today: LocalDate, onCheck: () -> Unit, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Edit account", onClick = onClick).heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(account.name, style = MaterialTheme.typography.titleSmall)
            val detail = when (account.type) {
                // What a friend's balance means needs words, which get the full width here.
                AccountType.DEBT -> when (balance.signum()) {
                    1 -> "owes you ${formatInr(balance)}"
                    -1 -> "you owe ${formatInr(balance.negate())}"
                    else -> "settled"
                }
                AccountType.SAVINGS -> account.goalPaise?.let { goalText(it, account.goalDate, balance, today) }
                else -> when {
                    result == null -> account.type.label
                    result.matches -> "${account.type.label}, ${checkedAgo(result.check.time, today)}, matches"
                    else -> differenceText(account.type, result.difference).let {
                        val short = if (it.startsWith("M³ has ")) it.removePrefix("M³ has ") else it.replaceFirstChar(Char::lowercase)
                        "${account.type.label}, $short"
                    }
                }
            }
            if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = if (account.type == AccountType.DEBT) MaterialTheme.typography.bodyLarge
                    else MaterialTheme.typography.bodySmall)
            val goal = account.goalPaise?.takeIf { account.type == AccountType.SAVINGS }
            if (goal != null) GoalBar(goalProgress(goal, account.goalDate, balance, today).share)
        }
        if (account.type in checkable && account.openingPaise == null) {
            if (account.archived) {
                Text("Set balance", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            } else TextButton(onClick = onCheck) { Text("Set balance", style = MaterialTheme.typography.labelLarge) }
        } else if (account.type != AccountType.DEBT) Text(formatInr(balance), style = MaterialTheme.typography.titleMedium)
    }
}
