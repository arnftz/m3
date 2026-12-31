package dev.m3.tracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate

@Composable
internal fun AccountPicker(
    label: String,
    accounts: List<Account>,
    selected: Long?,
    onSelect: (Long?) -> Unit,
    allowNone: Boolean = true,
    excluded: Long? = null,
    onCreate: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val choices = accounts.filter { it.id != excluded && (!it.archived || it.id == selected) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        OutlinedButton(
            onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp),
        ) {
            Text(accounts.firstOrNull { it.id == selected }?.name ?: if (allowNone) "Unassigned" else "Choose account")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (allowNone) DropdownMenuItem(text = { Text("Unassigned") }, onClick = {
                expanded = false
                onSelect(null)
            })
            for (account in choices) DropdownMenuItem(text = { Text(account.name) }, onClick = {
                expanded = false
                onSelect(account.id)
            })
            if (onCreate != null) DropdownMenuItem(text = { Text("New account") }, onClick = {
                expanded = false
                onCreate()
            })
            else if (choices.isEmpty() && !allowNone) DropdownMenuItem(
                text = { Text("No available accounts") }, onClick = {}, enabled = false,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountEditorSheet(
    account: Account?,
    onDismiss: () -> Unit,
    onSave: (String, AccountType, Long?, LocalDate?, Long?, LocalDate?) -> Unit,
    onArchive: ((Boolean) -> Unit)?,
    onShowPayments: (() -> Unit)?,
    onCheck: (() -> Unit)? = null,
) {
    var name by rememberSaveable(account?.id) { mutableStateOf(account?.name.orEmpty()) }
    var type by rememberSaveable(account?.id) { mutableStateOf(account?.type ?: AccountType.BANK) }
    var opening by rememberSaveable(account?.id) {
        mutableStateOf(account?.openingPaise?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty())
    }
    var date by rememberSaveable(account?.id) { mutableStateOf((account?.openingDate ?: LocalDate.now()).toString()) }
    val paise = opening.toBigDecimalOrNull()?.let {
        if (it.scale() in 0..2) runCatching { it.movePointRight(2).longValueExact() }.getOrNull() else null
    }
    val openingDate = runCatching { LocalDate.parse(date) }.getOrNull()
    var goal by rememberSaveable(account?.id) {
        mutableStateOf(account?.goalPaise?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty())
    }
    var goalDate by rememberSaveable(account?.id) { mutableStateOf(account?.goalDate?.toString().orEmpty()) }
    val goalPaise = if (type == AccountType.SAVINGS) parsePaise(goal) else null
    LedgerSheet(if (account == null) "New account" else "Edit account", onDismiss) {
        if (onShowPayments != null) TextButton(onClick = onShowPayments) { Text("See payments") }
        if (onCheck != null) OutlinedButton(
            onClick = onCheck, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp),
        ) { Text("Check balance") }
        LedgerField("Account name", name, { name = it })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in AccountType.entries) {
                FilterChip(selected = choice == type, onClick = { type = choice },
                    label = { Text(if (choice == AccountType.DEBT) "Friend" else choice.label) })
            }
        }
        if (type == AccountType.DEBT) Text("A positive balance means they owe you. A negative one means you owe them.",
            style = MaterialTheme.typography.bodySmall)
        LedgerField("Opening balance (optional)", opening, { opening = it })
        if (opening.isNotBlank()) {
            LedgerField("Opening date (YYYY-MM-DD)", date, { date = it })
            Text("Enter the balance at the start of this date. Tracked balances include activity from this date onwards.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (type == AccountType.SAVINGS) GoalFields(goal, { goal = it }, goalDate) { goalDate = it }
        AccentButton(
            "Save account", {
                onSave(name, type, paise, openingDate.takeIf { opening.isNotBlank() },
                    goalPaise, goalPaise?.let { runCatching { LocalDate.parse(goalDate) }.getOrNull() })
            },
            Modifier.fillMaxWidth(), name.isNotBlank() && (opening.isBlank() || (paise != null && openingDate != null)) &&
                (type != AccountType.SAVINGS || goal.isBlank() || goalPaise != null),
        )
        if (account != null && onArchive != null) {
            TextButton(onClick = { onArchive(!account.archived) }) {
                Text(if (account.archived) "Restore account" else "Archive account")
            }
        }
    }
}

@Composable
internal fun AssignAccountSheet(
    entry: Transaction,
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onNew: () -> Unit,
    onSave: (Long, Boolean) -> Unit,
) {
    var id by rememberSaveable(entry.id) { mutableStateOf(entry.details.accountId) }
    val alert = entry.alerts.singleOrNull()
    var rememberChoice by rememberSaveable(entry.id) { mutableStateOf(alert?.suffix != null) }
    LedgerSheet("Choose account", onDismiss) {
        if (alert?.suffix != null) Text("Kotak account ending in ${alert.suffix}")
        if (alert != null && alert.suffix == null) Text("The alert has no usable account digits.")
        AccountPicker("Account", accounts, id, { id = it }, allowNone = false, onCreate = onNew)
        if (alert != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = rememberChoice, onCheckedChange = { rememberChoice = it })
                Text(if (alert.suffix == null) "Use for future Kotak alerts with no account digits"
                    else "Remember this account for Kotak ••${alert.suffix}", Modifier.weight(1f))
            }
        }
        AccentButton(
            "Assign account", { id?.let { onSave(it, rememberChoice) } },
            Modifier.fillMaxWidth(), accounts.any { it.id == id && !it.archived },
        )
    }
}
