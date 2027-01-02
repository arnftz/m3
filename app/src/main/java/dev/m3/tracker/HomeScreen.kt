package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

internal class SetupStep(val title: String, val detail: String, val action: String, val run: () -> Unit)

private const val RECENT = 20

@Composable
internal fun HomeScreen(
    snapshot: LedgerSnapshot,
    today: LocalDate,
    setup: SetupStep?,
    onHide: (Boolean) -> Unit,
    onSetBalance: (Account, Long) -> Unit,
    onAccounts: () -> Unit,
    onNewAccount: () -> Unit,
    onOwed: () -> Unit,
    onNoAccount: () -> Unit,
    onCashFlow: () -> Unit,
    onScan: () -> Unit,
    onSearch: () -> Unit,
    onSort: () -> Unit,
    onOpen: (Transaction) -> Unit,
    onOuting: (Long) -> Unit,
    onGroup: (Transaction) -> Unit,
    onAllPayments: (YearMonth) -> Unit,
    onBudgets: () -> Unit,
    onRecurring: () -> Unit,
    onRemind: (RepeatSuggestion) -> Unit,
    onDeclineRepeat: (RepeatSuggestion) -> Unit,
) {
    val transactions = snapshot.transactions
    val money = remember(snapshot, today) { available(snapshot, today) }
    val hasBalance = money.counted.isNotEmpty()
    val current = YearMonth.from(today)
    var setupMonth by rememberSaveable { mutableStateOf<String?>(null) }
    val month = if (hasBalance) current else setupMonth?.let(YearMonth::parse)?.coerceAtMost(current) ?: current
    val flow = remember(snapshot, month) { monthFlow(snapshot, month) }
    val entries = remember(transactions, month) { transactions.filter { YearMonth.from(localDate(it.details.time)) == month } }
    val lines = remember(entries, snapshot) { listLines(entries, snapshot) }
    val recent = remember(lines) { lines.take(RECENT).groupBy { localDate(it.time) } }
    val dayTotals = remember(entries) {
        entries.groupBy { localDate(it.details.time) }.mapValues { (_, day) -> expenseTotal(day) }
    }
    val review = remember(transactions) { reviewText(transactions) }
    val budgets = remember(snapshot, month) { budgetStatuses(snapshot, month) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "top") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Money available", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge)
                    if (hasBalance) {
                        val hidden = LocalBalancesHidden.current
                        IconButton(onClick = { onHide(!hidden) }) {
                            Icon(if (hidden) LedgerIcons.EyeOff else LedgerIcons.Eye,
                                if (hidden) "Show balances" else "Hide balances")
                        }
                    }
                    IconButton(onClick = onScan) { Icon(LedgerIcons.Scan, "Scan and pay") }
                    IconButton(onClick = onSearch) { Icon(LedgerIcons.Search, "Search payments") }
                }
                // Nothing is known until the ledger has been read, so nothing is claimed.
                if (snapshot.loaded) {
                    if (!hasBalance) {
                        StartBalance(money.uncounted, onSetBalance, onAccounts, onNewAccount)
                        SetupMonthSummary(flow, month, today) { setupMonth = it.takeIf { it < current }?.toString() }
                    } else MoneyAvailable(snapshot, money, today, onAccounts, onOwed, onNoAccount)
                }
                if (hasBalance) {
                    if (setup != null) ActionStrip(setup.title, setup.action, setup.run, Modifier.padding(top = 16.dp), setup.detail)
                    if (review != null) ActionStrip(review, "Sort", onSort, Modifier.padding(top = 16.dp))
                    MonthSection(flow, monthName(month, today), onCashFlow)
                    budgetWarning(budgets)?.let { line ->
                        BudgetWarning(line, budgets.any { it.level == BudgetLevel.OVER }, onBudgets)
                    }
                    ComingUp(snapshot, today, onRecurring, onRemind, onDeclineRepeat,
                        suggest = setup == null && review == null)
                }
            }
        }
        if (snapshot.loaded && entries.isEmpty()) item(key = "empty") {
            EmptyNote("No payments yet this month. Kotak UPI payments appear here on their own, or tap the add button.")
        }
        recent.forEach { (date, dayEntries) ->
            item(key = date.toString()) { DayHeading(dayLabel(date, today), dayTotals[date] ?: 0) }
            items(dayEntries, key = { it.key }) { ListRow(it, snapshot.accounts, onOpen, onOuting, onGroup) }
        }
        if (lines.size > RECENT) item(key = "all") {
            TextButton(onClick = { onAllPayments(month) }, Modifier.fillMaxWidth()) { Text("See all ${lines.size} payments") }
        }
        if (snapshot.loaded && !hasBalance) item(key = "setupChart") {
            Column {
                BalanceLine(emptyList(), month, Modifier.padding(top = 8.dp),
                    emptyState = "Set an opening balance to see your balance history.")
                if (setup != null) ActionStrip(setup.title, setup.action, setup.run, Modifier.padding(top = 16.dp), setup.detail)
                if (review != null) ActionStrip(review, "Sort", onSort, Modifier.padding(top = 16.dp))
                budgetWarning(budgets)?.let { line ->
                    BudgetWarning(line, budgets.any { it.level == BudgetLevel.OVER }, onBudgets)
                }
                ComingUp(snapshot, today, onRecurring, onRemind, onDeclineRepeat,
                    suggest = setup == null && review == null)
            }
        }
        item(key = "recurring") { RepeatingLink(snapshot, today, onRecurring) }
    }
}

/** The balance, how it moved this month, where the bills will take it, and what it leaves out. */
@Composable
private fun MoneyAvailable(
    snapshot: LedgerSnapshot, money: Available, today: LocalDate, onAccounts: () -> Unit, onOwed: () -> Unit,
    onNoAccount: () -> Unit,
) {
    val month = YearMonth.from(today)
    val due = remember(snapshot, today) { stillDue(snapshot, today) }
    val points = remember(snapshot, today) { dailyBalances(money.counted, snapshot.transactions, today) }
    val forecast = remember(money, due, today) {
        if (due.dates.isEmpty()) emptyList() else (today.dayOfMonth..month.lengthOfMonth()).map { day ->
            val date = month.atDay(day)
            DayBalance(date, money.paise - due.dates.filter { it.first <= date }.sumOf { it.second })
        }
    }
    val unassigned = remember(snapshot) { withoutAccount(snapshot.transactions) }
    FitText(balanceText(money.paise),
        MaterialTheme.typography.displayLarge.copy(fontSize = 64.sp, lineHeight = 82.sp, letterSpacing = (-2).sp))
    val owed = remember(snapshot, today) { owed(snapshot, today) }
    val owedByDay = remember(snapshot, today) { dailyOwed(snapshot, today) }
    if (owed.isNotEmpty()) {
        val charted = points.count { YearMonth.from(it.date) == month } >= SHORTEST_LINE
        OwedLine(money.paise, owed, swatches = charted, onOwed)
    }
    BalanceLine(points, month, Modifier.padding(top = 8.dp), forecast, chartHeight = 150.dp, owed = owedByDay)
    val bills = if (due.count == 1) "1 bill" else "${due.count} bills"
    val card = if (due.onCard > 0) balanceText(due.onCard) else null
    val ahead = when {
        due.count > 0 -> "about ${balanceText(money.paise - due.paise)} after $bills due this month" +
            card?.let { ". $it more is on a card" }.orEmpty()
        card != null -> "$card due this month is on a card"
        else -> null
    }
    if (ahead != null) Text(ahead, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge)
    if (money.uncounted.isNotEmpty()) {
        val names = money.uncounted.joinToString { it.name }
        val fix = if (money.uncounted.size == 1) "Set its balance to include it." else "Set their balances to include them."
        Note("Not counted: $names. $fix", onAccounts)
    }
    if (unassigned.isNotEmpty()) {
        val total = inr(unassigned.sumOf { it.details.paise })
        val count = if (unassigned.size == 1) "1 payment has" else "${unassigned.size} payments have"
        Note("$total in $count no account", onNoAccount)
    }
}

@Composable
private fun Note(text: String, onClick: () -> Unit) {
    Row(
        Modifier.padding(top = 4.dp).fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
        Icon(LedgerIcons.Right, contentDescription = null)
    }
}

/** Before any balance is known: the shortest way to set one. */
@Composable
private fun StartBalance(
    accounts: List<Account>, onSetBalance: (Account, Long) -> Unit, onAccounts: () -> Unit, onNewAccount: () -> Unit,
) {
    val only = accounts.singleOrNull()
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (only != null) {
            var typed by rememberSaveable(only.id) { mutableStateOf("") }
            val paise = parseBalance(typed)
            val cash = only.type == AccountType.CASH
            Text("How much is in ${only.name} right now?",
                style = MaterialTheme.typography.headlineLarge.copy(lineHeight = 44.sp, letterSpacing = (-0.5).sp))
            Text((if (cash) "Count your cash." else "Type what your bank app shows.") + " M³ keeps it up to date from there.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Balance", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(typed, { typed = it },
                    Modifier.fillMaxWidth().semantics { contentDescription = "Balance in rupees" }, singleLine = true,
                    leadingIcon = { Text("₹") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    shape = RoundedCornerShape(14.dp))
            }
            AccentButton("Set balance", { paise?.let { onSetBalance(only, it) } },
                Modifier.fillMaxWidth().heightIn(min = 54.dp), paise != null)
        } else if (accounts.isNotEmpty()) {
            Text("Set your account balances to see how much money you have.", style = MaterialTheme.typography.titleLarge)
            AccentButton("Open accounts", onAccounts, Modifier.fillMaxWidth())
        } else {
            Text("Add an account to see how much money you have.", style = MaterialTheme.typography.titleLarge)
            AccentButton("Add account", onNewAccount, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SetupMonthSummary(flow: MonthFlow, month: YearMonth, today: LocalDate, onMonth: (YearMonth) -> Unit) {
    HorizontalDivider(Modifier.padding(top = 24.dp))
    MonthSwitcher(month, today, onMonth, Modifier.padding(top = 6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in listOf("In" to flow.received, "Out" to flow.spent, "Left over" to flow.left)) {
            Column(Modifier.weight(1f)) {
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Text(if (value < 0) "−${inr(-value)}" else inr(value), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** This month's money in, split into what went out and what is left. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MonthSection(flow: MonthFlow, name: String, onClick: () -> Unit) {
    val colors = MaterialTheme.ledger
    val short = flow.left < 0
    Column(Modifier.padding(top = 20.dp).fillMaxWidth().clickable(onClickLabel = "See cash flow", onClick = onClick)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.titleLarge)
            Text("${inr(flow.received)} in", color = colors.income, style = MaterialTheme.typography.titleMedium)
        }
        Row(
            Modifier.padding(vertical = 10.dp).fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp))
                .background(colors.markFaint),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (flow.spent > 0) Box(Modifier.weight(flow.spent.toFloat()).fillMaxHeight().background(colors.mark))
            if (flow.left > 0) Box(Modifier.weight(flow.left.toFloat()).fillMaxHeight().background(colors.accent))
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Amount(inr(flow.spent), "out", Alignment.Start)
            Amount(inr(abs(flow.left)), if (short) "more out than in" else "left over", Alignment.End)
        }
        val moved = listOfNotNull(
            flow.saved.takeIf { it != 0L }?.let { "${inr(abs(it))} ${if (it > 0) "to" else "from"} savings" },
            flow.lent.takeIf { it != 0L }?.let { "${inr(abs(it))} ${if (it > 0) "to" else "from"} friends" },
        )
        if (moved.isNotEmpty()) Text(moved.joinToString(), Modifier.padding(top = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Amount(amount: String, label: String, align: Alignment.Horizontal) {
    Column(horizontalAlignment = align) {
        Text(amount, style = MaterialTheme.typography.titleMedium)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}
