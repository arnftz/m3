package dev.m3.tracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

/** One part of a split payment: spending in a [category], or money lent to a [friend]. */
internal data class SplitPart(
    val paise: Long, val category: Category = Category(), val friend: String? = null, val note: String = "",
)

/** Every entry of the split payment [entry] belongs to, the first part first. Empty when it is not split. */
internal fun splitGroup(entry: Transaction, transactions: List<Transaction>): List<Transaction> {
    val rootId = entry.splitOf ?: entry.id
    val others = transactions.filter { it.splitOf == rootId }.sortedBy { it.id }
    val root = transactions.firstOrNull { it.id == rootId }
    return if (others.isEmpty() || root == null) emptyList() else listOf(root) + others
}

internal fun Transaction.isSplit(transactions: List<Transaction>): Boolean =
    splitOf != null || transactions.any { it.splitOf == id }

/**
 * Checks that [parts] make up [total] and puts a category part first, because the first part keeps the payment's
 * alerts and so has to stay an expense.
 */
internal fun orderParts(parts: List<SplitPart>, total: Long): List<SplitPart> {
    require(parts.size >= 2) { "A split needs at least two parts." }
    require(parts.all { it.paise > 0 }) { "Every part needs an amount." }
    require(parts.all { it.category.name.isNotBlank() != !it.friend.isNullOrBlank() }) {
        "Give each part either a category or a friend."
    }
    require(parts.all { it.paise <= total } && parts.sumOf { it.paise } == total) { "The parts must add up to ${inr(total)}." }
    val first = parts.indexOfFirst { it.friend.isNullOrBlank() }
    require(first >= 0) { "Give at least one part a category. Money all lent to friends is not a split." }
    return listOf(parts[first]) + parts.filterIndexed { index, _ -> index != first }
}

/** What is left for the last part, after the amounts typed for all the others. Negative when they exceed [total]. */
internal fun splitRemainder(total: Long, typed: List<String>): Long =
    total - typed.dropLast(1).sumOf { parsePaise(it) ?: 0 }

/** [total] in [count] equal shares; the paise left over go to the first. */
internal fun equalShares(total: Long, count: Int): List<Long> =
    List(count) { total / count + if (it == 0) total % count else 0 }

private fun plain(paise: Long): String = BigDecimal.valueOf(paise, 2).toPlainString()

private data class SplitRow(
    val amount: String = "", val lent: Boolean = false, val category: String = "", val subcategory: String = "",
    val friend: String = "", val note: String = "",
)

private val rowsSaver = listSaver<List<SplitRow>, String>(
    save = { rows ->
        rows.flatMap { listOf(it.amount, it.lent.toString(), it.category, it.subcategory, it.friend, it.note) }
    },
    restore = { saved ->
        saved.chunked(6).map { SplitRow(it[0], it[1].toBoolean(), it[2], it[3], it[4], it[5]) }
    },
)

/** In a payment's details: the way to split it, or the whole payment when it is split. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SplitSection(
    entry: Transaction, transactions: List<Transaction>, accounts: List<Account>,
    onSplit: () -> Unit, onUnsplit: () -> Unit,
) {
    val group = splitGroup(entry, transactions)
    if (group.isEmpty()) {
        if (entry.details.direction == Direction.EXPENSE && entry.details.accountId != null) {
            TextButton(onClick = onSplit) { Text("Split payment") }
        }
        return
    }
    HorizontalDivider()
    Text("Split payment, ${inr(group.sumOf { it.details.paise })} in all", style = MaterialTheme.typography.titleSmall)
    for (part in group) {
        val details = part.details
        val name = if (details.direction == Direction.TRANSFER) {
            "Lent to ${accounts.firstOrNull { it.id == details.destinationId }?.name.orEmpty()}"
        } else categoryText(details.category).ifBlank { "No category" }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
            Text(name, Modifier.weight(1f))
            Text(inr(details.paise))
        }
    }
    FlowRow {
        TextButton(onClick = onSplit) { Text("Edit split") }
        TextButton(onClick = onUnsplit) { Text("Undo split") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SplitSheet(entry: Transaction, snapshot: LedgerSnapshot, onDismiss: () -> Unit, onSave: (List<SplitPart>) -> Unit) {
    val group = remember(entry.id) { splitGroup(entry, snapshot.transactions) }
    val total = if (group.isEmpty()) entry.details.paise else group.sumOf { it.details.paise }
    var rows by rememberSaveable(entry.id, stateSaver = rowsSaver) {
        mutableStateOf(
            if (group.isEmpty()) listOf(
                SplitRow(category = entry.details.category.name, subcategory = entry.details.category.subcategory),
                SplitRow(),
            )
            else group.map { part ->
                val details = part.details
                val lent = details.direction == Direction.TRANSFER
                SplitRow(plain(details.paise), lent, details.category.name, details.category.subcategory,
                    snapshot.accounts.firstOrNull { lent && it.id == details.destinationId }?.name.orEmpty(), details.note)
            },
        )
    }
    val remainder = splitRemainder(total, rows.map { it.amount })
    val categories = snapshot.options[Direction.EXPENSE].orEmpty()
    val friends = snapshot.accounts.filter { it.type == AccountType.DEBT && !it.archived }
    fun set(index: Int, row: SplitRow) {
        rows = rows.mapIndexed { at, old -> if (at == index) row else old }
    }

    LedgerSheet("Split payment", onDismiss) {
        Text(inr(total), style = MaterialTheme.typography.displaySmall)
        rows.forEachIndexed { index, row ->
            key(index) {
                HorizontalDivider()
                Text("Part ${index + 1}", style = MaterialTheme.typography.titleSmall)
                if (index < rows.lastIndex) {
                    LedgerField("Amount (₹)", row.amount, { set(index, row.copy(amount = it)) }, keyboard = KeyboardType.Decimal)
                } else Text("The rest: ${inr(remainder.coerceAtLeast(0))}", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!row.lent, { set(index, row.copy(lent = false)) }, { Text("Category") })
                    FilterChip(row.lent, { set(index, row.copy(lent = true)) }, { Text("Friend") })
                }
                if (row.lent) {
                    if (friends.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        for (friend in friends) FilterChip(
                            friend.name.equals(row.friend.trim(), ignoreCase = true),
                            { set(index, row.copy(friend = friend.name)) }, { Text(friend.name) },
                        )
                    }
                    LedgerField("Friend’s name", row.friend, { set(index, row.copy(friend = it)) })
                } else CategoryMenu(categories, Category(row.category, row.subcategory)) {
                    set(index, row.copy(category = it.name, subcategory = it.subcategory))
                }
                if (rows.size > 2) TextButton(onClick = { rows = rows.filterIndexed { at, _ -> at != index } }) {
                    Text("Remove part ${index + 1}")
                }
            }
        }
        FlowRow {
            TextButton(onClick = {
                // The amount shown as the rest becomes a typed one.
                val last = rows.last().copy(amount = if (remainder > 0) plain(remainder) else "")
                rows = rows.dropLast(1) + last + SplitRow()
            }) { Text("Add another part") }
            TextButton(onClick = {
                rows = rows.zip(equalShares(total, rows.size)) { row, share -> row.copy(amount = plain(share)) }
            }) { Text("Split equally") }
        }
        val amounts = rows.dropLast(1).map { parsePaise(it.amount) } + remainder.takeIf { it > 0 }
        val named = rows.all { if (it.lent) it.friend.isNotBlank() else it.category.isNotBlank() }
        val problem = when {
            remainder < 0 -> "${inr(-remainder)} too much"
            remainder == 0L -> "Nothing is left for the last part"
            amounts.any { it == null } -> "Enter an amount for each part"
            !named -> "Choose a category or a friend for each part"
            rows.all { it.lent } -> "Give at least one part a category"
            else -> null
        }
        if (problem != null) Text(problem, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AccentButton("Save split", {
            onSave(rows.zip(amounts) { row, paise ->
                SplitPart(checkNotNull(paise), if (row.lent) Category() else Category(row.category, row.subcategory),
                    row.friend.trim().takeIf { row.lent }, row.note)
            })
        }, Modifier.fillMaxWidth(), problem == null)
    }
}

/** A short menu, because a full set of category chips for every part would bury the amounts. */
@Composable
private fun CategoryMenu(options: List<Category>, selected: Category, onSelect: (Category) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(categoryText(selected).ifBlank { "Choose a category" })
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            Column {
                for (option in options) DropdownMenuItem(
                    text = { Text(categoryText(option)) }, onClick = { open = false; onSelect(option) },
                )
            }
        }
    }
}
