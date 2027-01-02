package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import java.util.Locale

/** What a list of payments is made of. */
internal sealed interface ListLine {
    val key: String
    val time: Long
}

/** One row for a whole outing. [members] is all of it, also what falls outside the list shown. */
internal data class OutingLine(val outing: Outing, val members: List<Transaction>, override val time: Long) : ListLine {
    override val key get() = "outing ${outing.id}"
}

/**
 * The rows for [entries]. An outing stands at the last money spent on it, so friends paying back later don't move it.
 * In a list that covers only some of its days it stands at the last of those, so nothing disappears from a month.
 */
internal fun listLines(entries: List<Transaction>, snapshot: LedgerSnapshot): List<ListLine> {
    val outings = snapshot.outings.associateBy { it.id }
    val (grouped, single) = entries.partition { it.outing in outings }
    val rows = grouped.groupBy { it.outing }.map { (id, shown) ->
        val spending = shown.filter { it.details.direction == Direction.EXPENSE }
        OutingLine(outings.getValue(checkNotNull(id)), snapshot.transactions.filter { it.outing == id },
            spending.ifEmpty { shown }.maxOf { it.details.time })
    }
    return (rows + paymentLines(single)).sortedByDescending { it.time }
}

/** One row in a list of payments. A split bill carries the parts that went to friends, so it stays one row. */
internal data class PaymentLine(val entry: Transaction, val forFriends: List<Transaction> = emptyList(), val otherParts: Boolean = false) :
    ListLine {
    override val key get() = "payment ${entry.id}"
    override val time get() = entry.details.time
}

/**
 * Puts the friends' parts of each split bill on the bill's own row. When a filter leaves the bill out, its parts
 * stay as rows, so nothing that matches is ever hidden.
 */
internal fun paymentLines(entries: List<Transaction>): List<PaymentLine> {
    val shown = entries.mapTo(HashSet()) { it.id }
    val (friends, own) = entries.filter { it.splitOf in shown }.partition { it.details.direction == Direction.TRANSFER }
    val byBill = friends.groupBy { it.splitOf }
    val folded = friends.mapTo(HashSet()) { it.id }
    val divided = own.mapTo(HashSet()) { it.splitOf }
    return entries.filter { it.id !in folded }.map { PaymentLine(it, byBill[it.id].orEmpty(), it.id in divided) }
}

/** Money moved between the owner's own accounts and [other], a friend or savings. */
internal data class SideMove(val other: Account, val incoming: Boolean) {
    val text: String get() = "${if (incoming) "From" else "To"} ${other.name}"
}

/** Null for spending, income and moves between two of the owner's own accounts. */
internal fun sideMove(details: EntryDetails, accounts: List<Account>): SideMove? {
    if (details.direction != Direction.TRANSFER) return null
    fun side(id: Long?) = accounts.firstOrNull { it.id == id && (it.type == AccountType.DEBT || it.type == AccountType.SAVINGS) }
    val from = side(details.accountId)
    val to = side(details.destinationId)
    return when {
        from != null && to == null -> SideMove(from, true)
        to != null && from == null -> SideMove(to, false)
        else -> null
    }
}

/** One letter, or two when the name has two words or another name starts with the same letter. */
internal fun initials(name: String, names: List<String>): String {
    fun start(text: String, count: Int) =
        text.substring(0, text.offsetByCodePoints(0, minOf(count, text.codePointCount(0, text.length))))
    val words = name.trim().split(Regex("""\s+"""))
    val first = start(words.first(), 1)
    return when {
        words.size > 1 -> (first + start(words[1], 1)).uppercase(Locale.ROOT)
        names.any { !it.trim().equals(name.trim(), ignoreCase = true) && it.trim().startsWith(first, ignoreCase = true) } ->
            first.uppercase(Locale.ROOT) + start(words.first(), 2).removePrefix(first).lowercase(Locale.ROOT)
        else -> first.uppercase(Locale.ROOT)
    }
}

/** What a payment was for, or who it was to or from. */
internal fun lineDetail(line: PaymentLine, accounts: List<Account>): String {
    val (entry, forFriends) = line
    val details = entry.details
    fun account(id: Long?) = accounts.firstOrNull { it.id == id }?.name ?: "Unassigned"
    return when {
        details.direction == Direction.TRANSFER -> sideMove(details, accounts)?.text
            ?: "${account(details.accountId)} to ${account(details.destinationId)}"
        entry.needsAccount && entry.needsCategory -> "Needs a category and an account"
        entry.needsAccount -> "Needs an account"
        entry.needsCategory -> "Needs a category"
        entry.refundOf != null -> "Refund"
        forFriends.isNotEmpty() -> {
            val people = forFriends.map { it.details.destinationId }.distinct()
            val who = if (people.size == 1) account(people.single()) else "${people.size} friends"
            "${inr(forFriends.sumOf { it.details.paise })} for $who"
        }
        else -> categoryText(details.category)
    }
}

@Composable
internal fun ListRow(
    line: ListLine, accounts: List<Account>, onOpen: (Transaction) -> Unit, onOuting: (Long) -> Unit, onGroup: (Transaction) -> Unit,
) = when (line) {
    is OutingLine -> OutingRow(line, accounts) { onOuting(line.outing.id) }
    is PaymentLine -> PaymentRow(line, accounts, { onOpen(line.entry) }, onLongClick = { onGroup(line.entry) })
}

/** Without [onClick], [modifier] says what a tap does. [mark] replaces the icon. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PaymentRow(
    line: PaymentLine, accounts: List<Account>, onClick: (() -> Unit)?, detail: String? = null, modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null, mark: (@Composable () -> Unit)? = null,
) {
    val entry = line.entry
    val details = entry.details
    val move = sideMove(details, accounts)
    val incoming = details.direction == Direction.INCOME || move?.incoming == true
    val bill = line.forFriends.isNotEmpty()
    Row(
        (if (bill) Modifier.cardRow() else Modifier.fillMaxWidth()).then(modifier)
            .then(if (onClick == null) Modifier else Modifier.combinedClickable(
                onLongClickLabel = "Group with other payments".takeIf { onLongClick != null }, onLongClick = onLongClick,
                onClick = onClick))
            .heightIn(min = 56.dp)
            .padding(horizontal = if (bill) WIDER else 0.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp), Alignment.Center) {
            when {
                mark != null -> mark()
                move != null -> MoveMark(move, accounts)
                details.direction == Direction.TRANSFER -> Icon(LedgerIcons.Transfer, contentDescription = null)
                details.direction == Direction.INCOME && details.category.name.isBlank() ->
                    Icon(LedgerIcons.Income, contentDescription = null)
                else -> CategoryIcon(details.category.name)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(details.title, style = MaterialTheme.typography.titleSmall)
            val refunded = if (entry.refunded > 0) ", ${inr(entry.refunded)} refunded" else ""
            Text((detail ?: lineDetail(line, accounts)) + refunded, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (incoming) "+${inr(details.paise)}" else inr(details.paise), style = MaterialTheme.typography.titleMedium,
                color = if (incoming) MaterialTheme.ledger.income else Color.Unspecified,
            )
            // With parts in other categories too, this row is only one of the owner's parts.
            if (bill && !line.otherParts) Text("your part", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

internal val WIDER = 12.dp

/** The gray card behind a row that stands for several payments. */
@Composable
internal fun Modifier.cardRow() = padding(vertical = 4.dp).widened().clip(RoundedCornerShape(16.dp))
    .background(MaterialTheme.colorScheme.surfaceContainer).fillMaxWidth()

/** Lets a card reach past the list's side padding, so what is inside it lines up with the other rows. */
private fun Modifier.widened() = layout { measurable, constraints ->
    val extra = WIDER.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * extra,
        maxWidth = constraints.maxWidth + 2 * extra))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

/** The friend's initials, or the savings icon, with an arrow in or out. The row says the same in words. */
@Composable
private fun MoveMark(move: SideMove, accounts: List<Account>) {
    val arrow = if (move.incoming) LedgerIcons.In else LedgerIcons.Out
    if (move.other.type == AccountType.SAVINGS) RoundMark(arrow, move.incoming) {
        Icon(LedgerIcons.Savings, contentDescription = null, Modifier.size(20.dp))
    } else FriendMark(move.other.name, friendNames(accounts), arrow, move.incoming)
}

internal fun friendNames(accounts: List<Account>): List<String> =
    accounts.filter { it.type == AccountType.DEBT && !it.archived }.map { it.name }

@Composable
internal fun FriendMark(name: String, names: List<String>, badge: ImageVector? = null, green: Boolean = true) =
    RoundMark(badge, green) {
        val letters = initials(name, names)
        // Two letters are smaller and sit higher, clear of the badge.
        val one = letters.codePointCount(0, letters.length) == 1
        val size = with(LocalDensity.current) { (if (one) 15.dp else 13.dp).toSp() }
        Text(letters, if (one) Modifier else Modifier.offset(x = (-2).dp, y = (-2).dp), maxLines = 1, softWrap = false,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = size, lineHeight = size))
    }

@Composable
private fun RoundMark(badge: ImageVector?, green: Boolean, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colors = MaterialTheme.ledger
    Box(Modifier.size(36.dp).background(scheme.surfaceContainerHighest, CircleShape).clearAndSetSemantics {}, Alignment.Center) {
        content()
        if (badge != null) Box(
            Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 5.dp).size(20.dp)
                .background(scheme.background, CircleShape).padding(2.dp)
                .background(if (green) colors.accent else colors.mark, CircleShape),
            Alignment.Center,
        ) { Icon(badge, contentDescription = null, Modifier.size(10.dp), if (green) colors.onAccent else scheme.background) }
    }
}
