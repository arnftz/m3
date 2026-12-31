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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

@Composable
internal fun LedgerField(
    label: String, value: String, onChange: (String) -> Unit, singleLine: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(value, onChange, label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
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
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onSave: (EntryDetails) -> Unit,
) {
    val entry = existing?.details
    val key = existing?.id
    var direction by rememberSaveable(key) { mutableStateOf(entry?.direction ?: Direction.EXPENSE) }
    var amount by rememberSaveable(key) {
        mutableStateOf(entry?.let { BigDecimal.valueOf(it.paise, 2).toPlainString() }.orEmpty())
    }
    var party by rememberSaveable(key) { mutableStateOf(entry?.party.orEmpty()) }
    var category by rememberSaveable(key) { mutableStateOf(entry?.category?.name.orEmpty()) }
    var subcategory by rememberSaveable(key) { mutableStateOf(entry?.category?.subcategory.orEmpty()) }
    var notes by rememberSaveable(key) { mutableStateOf(entry?.notes.orEmpty()) }
    var tags by rememberSaveable(key) { mutableStateOf(entry?.tags?.joinToString(", ").orEmpty()) }
    var time by rememberSaveable(key) { mutableStateOf(entry?.time ?: System.currentTimeMillis()) }
    var account by rememberSaveable(key) { mutableStateOf(entry?.accountId) }
    var destination by rememberSaveable(key) { mutableStateOf(entry?.destinationId) }
    var more by rememberSaveable(key) { mutableStateOf(existing != null) }
    val paise = parsePaise(amount)
    val transfer = direction == Direction.TRANSFER
    val captured = existing?.alerts?.isNotEmpty() == true

    LedgerSheet(if (existing == null) "Add transaction" else "Edit transaction", onDismiss) {
        if (existing == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in Direction.entries) {
                    FilterChip(selected = direction == option, onClick = { direction = option }, label = { Text(option.label) })
                }
            }
        }
        LedgerField("Amount (₹)", amount, { amount = it }, keyboard = KeyboardType.Decimal)
        LedgerField(
            when (direction) {
                Direction.EXPENSE -> "Paid to"
                Direction.INCOME -> "Received from"
                Direction.TRANSFER -> "Description (optional)"
            }, party, { party = it },
        )
        if (!transfer) LedgerField("Category (optional)", category, { category = it })
        if (transfer) {
            AccountPicker("From account", accounts, account, { account = it }, false, destination)
            AccountPicker("To account", accounts, destination, { destination = it }, false, account)
            if (accounts.count { !it.archived } < 2) Text("Add two accounts in Accounts to record a transfer.")
        }
        if (existing == null) TextButton(onClick = { more = !more }) {
            Text(if (more) "Fewer details" else "More details")
        }
        if (more) {
            EntryTimeField(time) { time = it }
            if (!transfer && !captured) AccountPicker("Account", accounts, account, { account = it })
            if (!transfer && category.isNotBlank()) LedgerField("Subcategory", subcategory, { subcategory = it })
            LedgerField("Notes", notes, { notes = it }, singleLine = false)
            LedgerField("Tags (comma-separated)", tags, { tags = it })
        }
        Button(
            onClick = {
                paise?.let {
                    onSave(EntryDetails(it, direction, party, Category(category, subcategory), time, account,
                        destination.takeIf { transfer }, notes, distinctTags(tags.split(','))))
                }
            },
            enabled = paise != null && (!transfer || (account != null && destination != null && account != destination)),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (existing == null) "Save transaction" else "Save changes") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailsSheet(
    entry: Transaction,
    accounts: List<Account>,
    recentCategories: List<Category>,
    onDismiss: () -> Unit,
    onCategory: (Category) -> Unit,
    onAssign: () -> Unit,
    onEdit: () -> Unit,
    onTransfer: () -> Unit,
    onAddReceipt: () -> Unit,
    onViewReceipt: (Receipt) -> Unit,
    onRemoveReceipt: (Receipt) -> Unit,
    onDelete: () -> Unit,
) {
    val details = entry.details
    val transfer = details.direction == Direction.TRANSFER
    val account = accounts.firstOrNull { it.id == details.accountId }?.name
    val destination = accounts.firstOrNull { it.id == details.destinationId }?.name
    val defaults = when (details.direction) {
        Direction.EXPENSE -> listOf("Food", "Groceries", "Transport", "Shopping", "Bills", "Other")
        Direction.INCOME -> listOf("Salary", "Freelance", "Refund", "Gift", "Other")
        Direction.TRANSFER -> emptyList()
    }
    val suggestions = (recentCategories + defaults.map { Category(it) }).distinctBy { it.label.lowercase() }.take(7)

    LedgerSheet(details.party.ifBlank { details.direction.label }, onDismiss) {
        Text(signedAmount(details), style = MaterialTheme.typography.headlineMedium)
        Text(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).format(
            Instant.ofEpochMilli(details.time).atZone(ZoneId.systemDefault())))
        if (transfer) Text("${account ?: "Unassigned"} → ${destination ?: "Unassigned"}")
        else {
            Text("Account · ${account ?: "Unassigned"}")
            if (entry.alerts.isNotEmpty()) TextButton(onClick = onAssign) {
                Text(if (account == null) "Assign account" else "Change account")
            }
            Text(details.category.label.ifBlank { "Choose a category" }, style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (suggestion in suggestions) SuggestionChip(
                    onClick = { onCategory(suggestion) }, label = { Text(suggestion.label) },
                )
            }
        }
        if (details.notes.isNotBlank()) Text(details.notes)
        if (details.tags.isNotEmpty()) Text(details.tags.joinToString(" · "))
        if (entry.alerts.isEmpty()) Text("Source · Manual", style = MaterialTheme.typography.bodySmall)
        else for (alert in entry.alerts) {
            val metadata = listOfNotNull("Kotak UPI SMS", alert.direction.label,
                alert.suffix?.let { "••$it" }, alert.reference?.let { "Ref $it" })
            Text(metadata.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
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
        Button(onClick = onEdit, modifier = Modifier.fillMaxWidth()) { Text("Edit details") }
        if (entry.alerts.isNotEmpty() && entry.alerts.size < 2) TextButton(onClick = onTransfer) {
            Text(if (transfer) "Link a matching alert" else "Convert to transfer")
        }
        TextButton(onClick = onDelete) { Text("Delete transaction", color = MaterialTheme.colorScheme.error) }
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
        Text(signedAmount(entry.details))
        if (!transfer && (entry.details.accountId == null || entry.details.direction == Direction.INCOME)) {
            AccountPicker("From account", accounts, from, { from = it; selected = null }, false, to)
        } else Text("From · ${accounts.firstOrNull { it.id == from }?.name.orEmpty()}")
        if (!transfer && (entry.details.accountId == null || entry.details.direction == Direction.EXPENSE)) {
            AccountPicker("To account", accounts, to, { to = it; selected = null }, false, from)
        } else Text("To · ${accounts.firstOrNull { it.id == to }?.name.orEmpty()}")
        if (from != null && to != null) {
            if (!selecting) TextButton(onClick = { selecting = true }) { Text("Link a matching alert (optional)") }
            if (selecting && eligible.isEmpty()) Text("No eligible matching alerts.")
            if (selecting) for (match in eligible) {
                val detail = match.details
                val alert = match.alerts.singleOrNull()
                val time = alertTimeHeading.format(Instant.ofEpochMilli(alert?.time ?: detail.time).atZone(ZoneId.systemDefault()))
                val account = accounts.firstOrNull { it.id == detail.accountId }?.name
                val metadata = listOfNotNull(time, account, alert?.suffix?.let { "••$it" }, alert?.reference?.let { "Ref $it" })
                FilterChip(selected = selectedMatch == match.id,
                    onClick = { selected = match.id.takeUnless { it == selected } },
                    label = {
                        Column {
                            Text(listOf(detail.direction.label, detail.party).filter(String::isNotBlank).joinToString(" · "))
                            Text(metadata.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                    })
            }
        }
        val fromId = from
        val toId = to
        Button(
            onClick = { if (fromId != null && toId != null) onSave(fromId, toId, selectedMatch) },
            enabled = fromId != null && toId != null && fromId != toId && (!transfer || selectedMatch != null),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (transfer) "Link alert" else "Save transfer") }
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
