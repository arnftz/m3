package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.time.LocalDate

@Composable
internal fun AccountsScreen(
    snapshot: LedgerSnapshot,
    today: LocalDate,
    onHide: (Boolean) -> Unit,
    onOpen: (Account) -> Unit,
    onCheck: (Account) -> Unit,
    onNew: () -> Unit,
    onSettings: () -> Unit,
) {
    val hidden = LocalBalancesHidden.current
    val balances = remember(snapshot, today) {
        snapshot.accounts.associate { it.id to it.trackedBalance(snapshot.transactions, today) }
    }
    val money = remember(snapshot, today) { available(snapshot, today) }
    val (archived, active) = snapshot.accounts.partition { it.archived }
    val colors = MaterialTheme.ledger
    val shades = listOf(colors.accent, colors.mark, MaterialTheme.colorScheme.outline, colors.scale[2])
    // Each account's share of the bar, in the order of the list below it. One account alone has nothing to compare.
    val shares = money.counted.map { it to balances.getValue(it.id).toPaise() }.filter { it.second > 0 }
        .takeIf { it.size > 1 && !hidden }.orEmpty()
    val swatches = shares.mapIndexed { index, (account, _) -> account.id to shades[index % shades.size] }.toMap()
    val groups = listOf(
        "Accounts" to active.filter { it.type in checkable && it.type != AccountType.CARD },
        "Cards" to active.filter { it.type == AccountType.CARD },
        "Savings" to active.filter { it.type == AccountType.SAVINGS },
        "Friends" to active.filter { it.type == AccountType.DEBT },
        "Archived" to archived,
    )

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "total") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Money available", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge)
                    IconButton(onClick = { onHide(!hidden) }) {
                        Icon(if (hidden) LedgerIcons.EyeOff else LedgerIcons.Eye,
                            if (hidden) "Show balances" else "Hide balances")
                    }
                    IconButton(onClick = onSettings) { Icon(LedgerIcons.Settings, "Settings") }
                }
                if (money.counted.isNotEmpty()) {
                    FitText(balanceText(money.paise),
                        MaterialTheme.typography.displayMedium.copy(lineHeight = 77.sp, letterSpacing = (-2).sp))
                    if (shares.isNotEmpty()) ShareBar(shares.map { swatches.getValue(it.first.id) to it.second })
                    val without = money.uncounted.filter { it.openingPaise == null }
                    if (without.isNotEmpty()) Text(
                        "Not counted: ${without.joinToString(", ") { it.name }}. " +
                            if (without.size == 1) "Set its balance to include it." else "Set their balances to include them.",
                        Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else Text(
                    if (money.uncounted.isEmpty()) "Add a cash, bank or wallet account to see what you have."
                    else "Set a balance on an account to see what you have.",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
        }
        for ((title, accounts) in groups) if (accounts.isNotEmpty() || title == "Accounts") {
            item(key = title) {
                Row(Modifier.padding(top = 20.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    if (title == "Accounts") IconButton(onClick = onNew) { Icon(LedgerIcons.Add, "New account") }
                }
            }
            items(accounts, key = { it.id }) {
                val result = if (it.type in checkable && !it.archived) {
                    latestCheck(it, snapshot.checks, snapshot.transactions)
                } else null
                AccountRow(it, balances.getValue(it.id), result, today, if (shares.isEmpty()) null else swatches[it.id] ?: Color.Transparent, { onCheck(it) }) { onOpen(it) }
            }
        }
    }
}

@Composable
private fun ShareBar(shares: List<Pair<Color, Long>>) {
    // The amounts below say the same, so there is nothing for a screen reader here.
    Row(Modifier.padding(top = 10.dp).fillMaxWidth().height(14.dp).clip(RoundedCornerShape(6.dp)),
        Arrangement.spacedBy(2.dp)) {
        val total = shares.sumOf { it.second }.toFloat()
        for ((color, paise) in shares) {
            // A very small share stays visible.
            Box(Modifier.weight((paise / total).coerceAtLeast(0.02f)).fillMaxHeight().background(color))
        }
    }
}

@Composable
private fun AccountRow(
    account: Account, balance: BigDecimal, result: CheckResult?, today: LocalDate, swatch: Color?,
    onCheck: () -> Unit, onClick: () -> Unit,
) {
    val hidden = LocalBalancesHidden.current
    val paise = balance.toPaise()
    val unset = account.type in checkable && account.openingPaise == null
    val goal = account.goalPaise?.takeIf { account.type == AccountType.SAVINGS }
    val detail = when (account.type) {
        AccountType.DEBT -> when (balance.signum()) {
            1 -> "owes you"
            -1 -> "you owe"
            else -> "settled"
        }
        AccountType.SAVINGS -> goal?.let {
            if (hidden) "Goal of ${inr(it)}" else goalText(it, account.goalDate, balance, today)
        }
        else -> when {
            result != null && result.matches -> "${checkedAgo(result.check.time, today).replaceFirstChar(Char::uppercase)}, matches"
            result != null -> if (hidden) "Doesn’t match" else differenceText(account.type, result.difference)
            account.type == AccountType.CARD -> "Not part of money available"
            unset -> account.type.label
            else -> "Not checked yet"
        }
    }
    val amount = when {
        account.type == AccountType.DEBT -> balanceText(kotlin.math.abs(paise)).takeIf { paise != 0L }
        account.type == AccountType.CARD && paise < 0 -> "${balanceText(-paise)} owed"
        account.type == AccountType.CARD && paise > 0 -> "${balanceText(paise)} in credit"
        else -> balanceText(paise)
    }
    Column(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open account", onClick = onClick).heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val spendable = account.type in checkable && account.type != AccountType.CARD && !account.archived
            if (spendable && swatch != null) Box(Modifier.size(12.dp).background(swatch, RoundedCornerShape(4.dp)))
            if (account.type == AccountType.DEBT) Icon(LedgerIcons.People, contentDescription = null)
            Column(Modifier.weight(1f)) {
                Text(account.name, style = MaterialTheme.typography.titleSmall)
                if (detail != null && goal == null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (unset) {
                if (account.archived) {
                    Text("Set balance", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                } else TextButton(onClick = onCheck) { Text("Set balance", style = MaterialTheme.typography.labelLarge) }
            } else if (amount != null) Text(amount, style = MaterialTheme.typography.titleMedium)
            if (spendable) Icon(LedgerIcons.Right, contentDescription = null, Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (goal != null) {
            if (!hidden) GoalBar(goalProgress(goal, account.goalDate, balance, today).share)
            if (detail != null) Text(detail, Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}
