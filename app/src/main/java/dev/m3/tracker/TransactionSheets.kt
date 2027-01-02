package dev.m3.tracker

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LedgerSheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

@Composable
internal fun LedgerField(
    label: String, value: String, onChange: (String) -> Unit, singleLine: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text, focus: FocusRequester? = null,
) {
    OutlinedTextField(value, onChange, label = { Text(label) },
        modifier = Modifier.fillMaxWidth().then(if (focus == null) Modifier else Modifier.focusRequester(focus)),
        shape = RoundedCornerShape(14.dp),
        singleLine = singleLine, keyboardOptions = KeyboardOptions(keyboardType = keyboard))
}

private val dateHeading = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val timeHeading = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val alertTimeHeading = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

@Composable
private fun EntryTimeField(time: Long, onChange: (Long) -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val local = Instant.ofEpochMilli(time).atZone(zone)
    Text("Date and time", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
            DatePickerDialog(context, { _, year, month, day ->
                val date = java.time.LocalDate.of(year, month + 1, day)
                onChange(date.atTime(local.toLocalTime()).atZone(zone).toInstant().toEpochMilli())
            }, local.year, local.monthValue - 1, local.dayOfMonth).show()
        }) { Text(dateHeading.format(local)) }
        TextButton(onClick = {
            TimePickerDialog(context, { _, hour, minute ->
                onChange(local.withHour(hour).withMinute(minute).toInstant().toEpochMilli())
            }, local.hour, local.minute, android.text.format.DateFormat.is24HourFormat(context)).show()
        }) { Text(timeHeading.format(local)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryEditorSheet(
    existing: Transaction?,
    snapshot: LedgerSnapshot,
    round: Int,
    onDismiss: () -> Unit,
    /** What a new entry starts with. */
    prefill: EntryDetails? = null,
    /** A part of a split payment: its amount and accounts change only through the split. Before [onSave] for trailing lambdas. */
    locked: Boolean = false,
    onSave: (EntryDetails, again: Boolean) -> Unit,
) {
    val accounts = snapshot.accounts
    val entry = existing?.details ?: prefill
    val key = existing?.id
    // "Save and add another" starts a new round: the date, type and account stay, the rest clears.
    val lastAccount = remember(key) {
        snapshot.transactions.filter { it.details.direction != Direction.TRANSFER }.maxByOrNull { it.id }?.details?.accountId
            ?.takeIf { id -> accounts.any { it.id == id && !it.archived } }
    }
    var direction by rememberSaveable(key) { mutableStateOf(entry?.direction ?: Direction.EXPENSE) }
    var amount by rememberSaveable(key, round) {
        mutableStateOf(entry?.let { BigDecimal.valueOf(it.paise, 2).toPlainString() }.orEmpty())
    }
    var party by rememberSaveable(key, round) { mutableStateOf(entry?.party.orEmpty()) }
    var category by rememberSaveable(key, round) { mutableStateOf(entry?.category?.name.orEmpty()) }
    var subcategory by rememberSaveable(key, round) { mutableStateOf(entry?.category?.subcategory.orEmpty()) }
    var note by rememberSaveable(key, round) { mutableStateOf(entry?.note.orEmpty()) }
    var categoryTouched by rememberSaveable(key, round) { mutableStateOf(existing != null) }
    var notes by rememberSaveable(key, round) { mutableStateOf(entry?.notes.orEmpty()) }
    var tags by rememberSaveable(key, round) { mutableStateOf(entry?.tags?.joinToString(", ").orEmpty()) }
    var time by rememberSaveable(key) { mutableStateOf(entry?.time ?: System.currentTimeMillis()) }
    var account by rememberSaveable(key) { mutableStateOf(if (entry == null) lastAccount else entry.accountId) }
    var destination by rememberSaveable(key) { mutableStateOf(entry?.destinationId) }
    var more by rememberSaveable(key) { mutableStateOf(entry != null && (entry.notes.isNotBlank() || entry.tags.isNotEmpty())) }
    val paise = parsePaise(amount)
    val transfer = direction == Direction.TRANSFER
    val captured = existing?.alerts?.isNotEmpty() == true
    val ranking = remember(direction, party, note, paise, snapshot) {
        // A hand-typed note can match earlier notes the way a payee does.
        rankCategories(EntryDetails(paise ?: 0, direction, party.ifBlank { note }, Category(), time),
            snapshot.transactions, snapshot.options, key)
    }
    val chosen = if (categoryTouched) Category(category, subcategory) else ranking.best.takeIf { paise != null } ?: Category()
    val amountFocus = remember { FocusRequester() }
    LaunchedEffect(round) { if (entry == null) runCatching { amountFocus.requestFocus() } }

    LedgerSheet(if (existing == null) "Add transaction" else "Edit transaction", onDismiss) {
        if (existing == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in Direction.entries) {
                    FilterChip(selected = direction == option, onClick = {
                        direction = option
                        category = ""
                        subcategory = ""
                        categoryTouched = false
                    }, label = { Text(option.label) })
                }
            }
        }
        if (locked) Text(paise?.let(::inr).orEmpty(), style = MaterialTheme.typography.titleLarge)
        else LedgerField("Amount (₹)", amount, { amount = it }, keyboard = KeyboardType.Decimal, focus = amountFocus)
        LedgerField(
            when (direction) {
                Direction.EXPENSE -> "Paid to (optional)"
                Direction.INCOME -> "Received from (optional)"
                Direction.TRANSFER -> "Description (optional)"
            }, party, { party = it },
        )
        LedgerField("Note", note, { note = it })
        if (!transfer) CategoryPicker(ranking, chosen) {
            category = it.name
            subcategory = it.subcategory
            categoryTouched = true
        }
        if (!transfer && !captured && !locked) AccountPicker("Account", accounts, account, { account = it })
        if (transfer && !locked) {
            AccountPicker("From account", accounts, account, { account = it }, false, destination)
            AccountPicker("To account", accounts, destination, { destination = it }, false, account)
            if (accounts.count { !it.archived } < 2) Text("Add two accounts in Accounts to record a transfer.")
        }
        EntryTimeField(time) { time = it }
        TextButton(onClick = { more = !more }) {
            Text(if (more) "Fewer details" else "Description and tags")
        }
        if (more) {
            LedgerField("Description", notes, { notes = it }, singleLine = false)
            LedgerField("Tags (comma-separated)", tags, { tags = it })
        }
        val valid = paise != null && (!transfer || (account != null && destination != null && account != destination))
        fun submit(again: Boolean) {
            if (paise != null) onSave(EntryDetails(paise, direction, party, if (transfer) Category() else chosen, time, account,
                destination.takeIf { transfer }, notes, distinctTags(tags.split(',')), note), again)
        }
        AccentButton(if (existing == null) "Save" else "Save changes", { submit(false) }, Modifier.fillMaxWidth(), valid)
        if (existing == null && prefill == null) TextButton(
            onClick = { submit(true) }, enabled = valid, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Save and add another") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsSheet(
    entry: Transaction,
    accounts: List<Account>,
    ranking: CategoryRanking,
    onDismiss: () -> Unit,
    onCategory: (Category) -> Unit,
    onAssign: () -> Unit,
    onEdit: () -> Unit,
    onTransfer: () -> Unit,
    onAddReceipt: () -> Unit,
    onViewReceipt: (Receipt) -> Unit,
    onRemoveReceipt: (Receipt) -> Unit,
    onDelete: () -> Unit,
    outing: String? = null,
    onOuting: () -> Unit = {},
    repeats: String? = null,
    onRepeats: () -> Unit = {},
    refund: @Composable () -> Unit = {},
    split: Boolean = false,
    splitSection: @Composable () -> Unit = {},
) {
    val details = entry.details
    val transfer = details.direction == Direction.TRANSFER
    val account = accounts.firstOrNull { it.id == details.accountId }?.name
    val destination = accounts.firstOrNull { it.id == details.destinationId }?.name
    val suggestions = if (entry.refundOf == null) ranking.pairs.take(10) else emptyList()

    LedgerSheet(details.title, onDismiss) {
        Text(amountText(details), style = MaterialTheme.typography.displaySmall,
            color = if (details.direction == Direction.INCOME) MaterialTheme.ledger.income else Color.Unspecified)
        if (details.note.isNotBlank() && details.party.isNotBlank()) Text(details.party)
        Text(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).format(
            Instant.ofEpochMilli(details.time).atZone(ZoneId.systemDefault())))
        // Tapping a split bill is how to see who each part was for, so that comes first.
        if (split) splitSection()
        if (transfer) Text("${account ?: "Unassigned"} to ${destination ?: "Unassigned"}")
        else {
            Text("Account: ${account ?: "Unassigned"}")
            if (entry.alerts.isNotEmpty() && !split) TextButton(onClick = onAssign) {
                Text(if (account == null) "Assign account" else "Change account")
            }
            if (entry.refundOf == null) Text(categoryText(details.category).ifBlank { "Choose a category" }, style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (suggestion in suggestions) SuggestionChip(
                    onClick = { onCategory(suggestion) }, label = { Text(categoryText(suggestion)) },
                )
            }
        }
        refund()
        if (details.notes.isNotBlank()) Text(details.notes)
        if (details.tags.isNotEmpty()) Text(details.tags.joinToString(", "))
        if (entry.alerts.isEmpty()) Text("Added by hand", style = MaterialTheme.typography.bodySmall)
        else for (alert in entry.alerts) {
            val metadata = listOfNotNull(AlertSource.ofKey(alert.key).label, alert.direction.label,
                alert.suffix?.let { "••$it" }, alert.reference?.let { "Ref $it" })
            Text(metadata.joinToString(", "), style = MaterialTheme.typography.bodySmall)
        }
        if (!split) splitSection()
        HorizontalDivider()
        Text("Receipts", style = MaterialTheme.typography.titleSmall)
        for (receipt in entry.receipts) {
            Row {
                TextButton(onClick = { onViewReceipt(receipt) }, modifier = Modifier.weight(1f)) { Text(receipt.name) }
                TextButton(onClick = { onRemoveReceipt(receipt) }) { Text("Remove") }
            }
        }
        TextButton(onClick = onAddReceipt) { Text("Add receipt photo") }
        HorizontalDivider()
        AccentButton("Edit details", onEdit, Modifier.fillMaxWidth())
        TextButton(onClick = onOuting) { Text(if (outing == null) "Group with other payments" else "Open $outing") }
        if (repeats != null) TextButton(onClick = onRepeats) { Text(repeats) }
        if (!split && entry.alerts.distinctBy { it.direction }.size == 1) TextButton(onClick = onTransfer) {
            Text(if (transfer) "Link a matching alert" else "Convert to transfer")
        }
        TextButton(onClick = onDelete) { Text(if (split) "Delete whole payment" else "Delete transaction", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun TransferSheet(
    entry: Transaction,
    accounts: List<Account>,
    candidates: List<Transaction>,
    onDismiss: () -> Unit,
    onSave: (Long, Long, Long?) -> Unit,
) {
    val transfer = entry.details.direction == Direction.TRANSFER
    var from by rememberSaveable(entry.id) {
        mutableStateOf(entry.details.accountId.takeUnless { entry.details.direction == Direction.INCOME })
    }
    var to by rememberSaveable(entry.id) {
        mutableStateOf(if (transfer) entry.details.destinationId else entry.details.accountId.takeIf {
            entry.details.direction == Direction.INCOME
        })
    }
    var selected by rememberSaveable(entry.id) { mutableStateOf<Long?>(null) }
    var selecting by rememberSaveable(entry.id) { mutableStateOf(transfer) }
    val eligible = candidates.filter { candidate ->
        val direction = candidate.details.direction
        val expected = if (direction == Direction.INCOME) to else from
        (!transfer || entry.alerts.none { it.direction == direction }) &&
            (candidate.details.accountId == null || candidate.details.accountId == expected)
    }
    val selectedMatch = selected.takeIf { id -> eligible.any { it.id == id } }
    LedgerSheet(if (transfer) "Link a matching alert" else "Convert to transfer", onDismiss) {
        Text(amountText(entry.details), style = MaterialTheme.typography.titleLarge)
        if (!transfer && (entry.details.accountId == null || entry.details.direction == Direction.INCOME)) {
            AccountPicker("From account", accounts, from, { from = it; selected = null }, false, to)
        } else Text("From ${accounts.firstOrNull { it.id == from }?.name.orEmpty()}")
        if (!transfer && (entry.details.accountId == null || entry.details.direction == Direction.EXPENSE)) {
            AccountPicker("To account", accounts, to, { to = it; selected = null }, false, from)
        } else Text("To ${accounts.firstOrNull { it.id == to }?.name.orEmpty()}")
        if (from != null && to != null) {
            if (!selecting) TextButton(onClick = { selecting = true }) { Text("Link a matching alert (optional)") }
            if (selecting && eligible.isEmpty()) Text("No eligible matching alerts.")
            if (selecting) for (match in eligible) {
                val detail = match.details
                val alert = match.alerts.firstOrNull()
                val time = alertTimeHeading.format(Instant.ofEpochMilli(alert?.time ?: detail.time).atZone(ZoneId.systemDefault()))
                val account = accounts.firstOrNull { it.id == detail.accountId }?.name
                val metadata = listOfNotNull(time, account, match.suffix?.let { "••$it" }, match.alerts.firstNotNullOfOrNull { it.reference }?.let { "Ref $it" })
                FilterChip(selected = selectedMatch == match.id,
                    onClick = { selected = match.id.takeUnless { it == selected } },
                    label = {
                        Column {
                            Text(listOf(detail.direction.label, detail.party).filter(String::isNotBlank).joinToString(", "))
                            Text(metadata.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                    })
            }
        }
        val fromId = from
        val toId = to
        AccentButton(
            if (transfer) "Link alert" else "Save transfer",
            { if (fromId != null && toId != null) onSave(fromId, toId, selectedMatch) },
            Modifier.fillMaxWidth(), fromId != null && toId != null && fromId != toId && (!transfer || selectedMatch != null),
        )
    }
}

@Composable
internal fun ReceiptPreview(receipt: Receipt, files: ReceiptFiles, onDismiss: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, receipt.id) {
        value = withContext(Dispatchers.IO) { files.preview(receipt.id) }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(receipt.name) },
        text = {
            val image = bitmap
            if (image != null) Image(image.asImageBitmap(), receipt.name, Modifier.fillMaxWidth().heightIn(max = 420.dp))
            else Text("Receipt preview is unavailable or still loading.")
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}
