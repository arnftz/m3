package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate

/** What one friend's share of an outing came to, and how much of it they sent back. */
internal data class OutingFriend(val account: Account, val share: Long, val returned: Long) {
    /** Negative when they sent more than their share. */
    val left: Long get() = share - returned
}

internal data class OutingCategory(val name: String, val paise: Long, val payments: List<Transaction>)

/** An outing in numbers. [mine] is the owner's own spending, which counts in its own categories and days as always. */
internal data class OutingSummary(
    val mine: Long,
    val categories: List<OutingCategory>,
    val friends: List<OutingFriend>,
    /** Income, and moves that have nothing to do with a friend. They are listed but not added up. */
    val other: List<Transaction>,
) {
    val paid: Long get() = mine + friends.sumOf { it.share }
    val back: Long get() = friends.sumOf { minOf(it.returned, it.share) }
    val left: Long get() = friends.sumOf { it.left.coerceAtLeast(0) }
    val extra: Long get() = friends.sumOf { (-it.left).coerceAtLeast(0) }
}

internal fun outingSummary(members: List<Transaction>, accounts: List<Account>): OutingSummary {
    val spending = members.filter { it.details.direction == Direction.EXPENSE }
    val categories = spending.groupBy { it.details.category.name }
        .map { (name, payments) -> OutingCategory(name, expenseTotal(payments), payments) }
        .sortedByDescending { it.paise }
    fun friendMove(entry: Transaction) = sideMove(entry.details, accounts)?.takeIf { it.other.type == AccountType.DEBT }
    val friends = members.mapNotNull { entry -> friendMove(entry)?.let { it to entry.details.paise } }
        .groupBy { it.first.other }
        .map { (friend, moves) ->
            val (from, to) = moves.partition { it.first.incoming }
            OutingFriend(friend, to.sumOf { it.second }, from.sumOf { it.second })
        }
        .sortedWith(compareByDescending<OutingFriend> { it.left }.thenBy { it.account.name })
    return OutingSummary(expenseTotal(spending), categories, friends,
        members.filter { it.details.direction != Direction.EXPENSE && friendMove(it) == null })
}

private fun outingDetail(line: OutingLine, accounts: List<Account>): String {
    val summary = outingSummary(line.members, accounts)
    return when {
        summary.left > 0 -> "${inr(summary.left)} still to come back"
        summary.extra > 0 -> "${inr(summary.extra)} more came back than was due"
        summary.friends.isNotEmpty() -> "Everyone paid you back"
        else -> paymentCount(paymentLines(line.members).size)
    }
}

internal fun paymentCount(count: Int): String = if (count == 1) "1 payment" else "$count payments"

@Composable
internal fun OutingRow(line: OutingLine, accounts: List<Account>, onClick: () -> Unit) {
    val summary = remember(line, accounts) { outingSummary(line.members, accounts) }
    Row(
        Modifier.cardRow().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = WIDER, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), Alignment.Center) { Icon(LedgerIcons.Group, contentDescription = null) }
        Column(Modifier.weight(1f)) {
            Text(line.outing.name, style = MaterialTheme.typography.titleSmall)
            Text(outingDetail(line, accounts), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(inr(summary.mine), style = MaterialTheme.typography.titleMedium)
            if (summary.friends.isNotEmpty()) Text("your part", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** The owner's part by category, then one line per friend. */
@Composable
internal fun OutingPage(
    snapshot: LedgerSnapshot, outingId: Long?, onBack: () -> Unit, onEdit: (Outing) -> Unit, onUngroup: (Outing) -> Unit,
    onOpen: (Transaction) -> Unit, onFriend: (Account) -> Unit,
) {
    // Briefly missing after a restart or an ungroup.
    val outing = snapshot.outings.firstOrNull { it.id == outingId } ?: return
    val accounts = snapshot.accounts
    val members = remember(snapshot, outingId) { snapshot.transactions.filter { it.outing == outingId } }
    val summary = remember(members, accounts) { outingSummary(members, accounts) }
    val names = remember(accounts) { friendNames(accounts) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    var ungrouping by rememberSaveable { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "top") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, Modifier.offset(x = (-12).dp)) { Icon(LedgerIcons.Left, "Back") }
                    Text(outing.name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { onEdit(outing) }) { Icon(LedgerIcons.Edit, "Change name or payments") }
                }
                FitText(inr(summary.mine), MaterialTheme.typography.displaySmall)
                if (summary.friends.isNotEmpty()) {
                    Text("your part of ${inr(summary.paid)} paid", color = quiet, style = MaterialTheme.typography.bodyMedium)
                    OutingBar(summary)
                } else Text("${paymentCount(paymentLines(members).size)} in all", color = quiet,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        for (category in summary.categories) {
            item(key = "category ${category.name}") {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 2.dp), Arrangement.spacedBy(12.dp),
                    Alignment.CenterVertically) {
                    CategoryIcon(category.name)
                    Text(categoryLabel(category.name).ifBlank { "Needs a category" }, Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                    Text(inr(category.paise), style = MaterialTheme.typography.titleMedium)
                }
            }
            items(category.payments, key = { it.id }) { entry ->
                val shared = members.any { it.splitOf == entry.id && it.details.direction == Direction.TRANSFER }
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(entry) }.heightIn(min = 44.dp).padding(start = 36.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Text(entry.details.title + if (shared) ", your part" else "", Modifier.weight(1f), color = quiet,
                        style = MaterialTheme.typography.bodyMedium)
                    Text(inr(entry.spent), color = quiet, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (summary.friends.isNotEmpty()) {
            val (settled, open) = summary.friends.partition { it.left == 0L }
            item(key = "friends") { SectionHead("Friends") }
            items(open, key = { "friend ${it.account.id}" }) { friend ->
                FriendRow(
                    { FriendMark(friend.account.name, names) }, friend.account.name,
                    inr(friend.share) + if (friend.returned > 0) ", ${inr(friend.returned)} paid back" else ", nothing paid back yet",
                    if (friend.left > 0) "${inr(friend.left)} left" else "${inr(-friend.left)} extra",
                    Modifier.clickable { onFriend(friend.account) },
                )
            }
            if (settled.isNotEmpty()) item(key = "settled") {
                val shares = settled.map { it.share }.distinct()
                FriendRow(
                    { FriendMark(settled.first().account.name, names, LedgerIcons.Check) },
                    settled.joinToString(", ") { it.account.name },
                    if (shares.size == 1) inr(shares.single()) + if (settled.size > 1) " each" else ""
                    else "${inr(settled.sumOf { it.share })} in all",
                    "settled", quiet = true,
                )
            }
        }
        if (summary.other.isNotEmpty()) {
            item(key = "other") { SectionHead("Other money") }
            items(summary.other, key = { it.id }) { PaymentRow(PaymentLine(it), accounts, { onOpen(it) }) }
        }
        item(key = "ungroup") {
            TextButton(onClick = { ungrouping = true }, Modifier.padding(top = 18.dp).offset(x = (-12).dp)) { Text("Ungroup") }
        }
    }
    if (ungrouping) AlertDialog(
        onDismissRequest = { ungrouping = false },
        title = { Text("Ungroup ${outing.name}?") },
        text = { Text("The payments stay as they are and go back to being separate rows.") },
        confirmButton = { TextButton(onClick = { ungrouping = false; onUngroup(outing) }) { Text("Ungroup") } },
        dismissButton = { TextButton(onClick = { ungrouping = false }) { Text("Cancel") } },
    )
}

@Composable
private fun SectionHead(text: String) = Text(text, Modifier.padding(top = 22.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium)

@Composable
private fun FriendRow(
    mark: @Composable () -> Unit, name: String, detail: String, amount: String, modifier: Modifier = Modifier, quiet: Boolean = false,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 7.dp), Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically) {
        mark()
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Text(amount, color = if (quiet) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
            style = MaterialTheme.typography.titleSmall)
    }
}

/** What was paid, divided into the owner's part, what came back and what is still to come. The words repeat it. */
@Composable
private fun OutingBar(summary: OutingSummary) {
    val colors = MaterialTheme.ledger
    val parts = listOf(
        Triple(summary.mine, colors.mark, "yours"), Triple(summary.back, colors.accent, "paid back"),
        Triple(summary.left, colors.owedArea, "to come back"),
    ).filter { it.first > 0 }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp).height(34.dp).clip(RoundedCornerShape(10.dp))
        .clearAndSetSemantics {}, Arrangement.spacedBy(2.dp)) {
        for ((paise, color) in parts) Spacer(Modifier.weight(paise.toFloat()).height(34.dp).background(color))
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.Start)) {
        for ((paise, color, label) in parts) Row(Modifier.weight(1f)) {
            Box(Modifier.padding(top = 7.dp, end = 6.dp).size(9.dp).background(color, RoundedCornerShape(3.dp)))
            Column {
                Text(inr(paise), style = MaterialTheme.typography.titleSmall)
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private val idSaver = listSaver<Set<Long>, Long>(save = { it.toList() }, restore = { it.toSet() })

/** Tick payments to group. [outing] is the one being changed, or null for a new one that starts from [startId]. */
@Composable
internal fun OutingPicker(
    snapshot: LedgerSnapshot, today: LocalDate, outing: Outing?, startId: Long?, onClose: () -> Unit,
    onSave: (String, Set<Long>) -> Unit,
) {
    val accounts = snapshot.accounts
    // Payments in another group are left out: a payment belongs to one.
    val lines = remember(snapshot, outing) {
        paymentLines(snapshot.transactions.filter { it.outing == null || it.outing == outing?.id })
    }
    val start = remember { snapshot.transactions.firstOrNull { it.id == startId } }
    var ticked by rememberSaveable(stateSaver = idSaver) {
        mutableStateOf(if (outing != null) lines.filter { it.entry.outing == outing.id }.map { it.entry.id }.toSet()
            else setOfNotNull(start?.let { it.splitOf ?: it.id }))
    }
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf(outing?.name ?: start?.details?.title.orEmpty()) }
    val days = remember(lines) { lines.groupBy { localDate(it.time) }.toList() }
    val first = remember {
        var index = 0
        for ((_, payments) in days) {
            if (payments.any { it.entry.id in ticked }) break
            index += payments.size + 1
        }
        index
    }
    val chosen = lines.map { it.entry.id }.filter { it in ticked }.toSet()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(LedgerIcons.Close, "Cancel") }
            Text("${chosen.size} selected", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        LazyColumn(Modifier.weight(1f), rememberLazyListState(first), PaddingValues(horizontal = 20.dp)) {
            for ((date, payments) in days) {
                item(key = date.toString()) { DayHeading(dayLabel(date, today), 0) }
                items(payments, key = { it.entry.id }) { line ->
                    val id = line.entry.id
                    PaymentRow(
                        line, accounts, onClick = null,
                        modifier = Modifier.toggleable(id in ticked, role = Role.Checkbox) {
                            ticked = if (it) ticked + id else ticked - id
                        },
                        mark = {
                            Checkbox(id in ticked, onCheckedChange = null, colors = CheckboxDefaults.colors(
                                checkedColor = MaterialTheme.ledger.accent, checkmarkColor = MaterialTheme.ledger.onAccent))
                        },
                    )
                }
            }
        }
        AccentButton(if (outing == null) "Group into one" else "Save", { naming = true },
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).heightIn(min = 54.dp), chosen.isNotEmpty())
    }
    if (naming) AlertDialog(
        onDismissRequest = { naming = false },
        title = { Text("What was it?") },
        text = { LedgerField("Name", name, { name = it }) },
        confirmButton = {
            TextButton(onClick = { naming = false; onSave(name, chosen) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } },
    )
}
