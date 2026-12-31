package dev.m3.tracker

import android.Manifest
import android.content.Intent
import android.icu.text.NumberFormat
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class Filter(val label: String) {
    ALL("All"), EXPENSE("Expenses"), INCOME("Income"), TRANSFER("Transfers"), REVIEW("Review")
}

@Composable
internal fun TransactionScreen(ledger: Ledger, smsInitiallyEnabled: Boolean) {
    val snapshot by ledger.snapshot.collectAsState()
    val transactions = snapshot.transactions
    val context = LocalContext.current
    val files = remember(context) { ReceiptFiles(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var smsEnabled by remember { mutableStateOf(smsInitiallyEnabled) }
    val askForSms = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        smsEnabled = it
        if (!it) scope.launch { snackbar.showSnackbar("Kotak SMS access is off. You can enable it in app settings.") }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var accountEditorFrom by rememberSaveable { mutableStateOf("accounts") }
    var accountEditorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var accountFilter by rememberSaveable { mutableStateOf<Long?>(null) }
    var receiptTarget by rememberSaveable { mutableStateOf<Long?>(null) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var removingReceiptId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var addRound by rememberSaveable { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var changeError by rememberSaveable { mutableStateOf<String?>(null) }
    fun change(after: () -> Unit = {}, work: () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { work() }
                after()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                changeError = error.message ?: "Check the transaction details."
            } catch (_: Exception) {
                changeError = "Couldn’t save the change. Try again."
            } finally {
                saving = false
            }
        }
    }

    val pickReceipt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = receiptTarget
        receiptTarget = null
        if (id != null && uri != null) change {
            val receipt = files.copy(uri)
            try {
                ledger.addReceipt(id, receipt)
            } catch (error: Exception) {
                files.delete(receipt.id)
                throw error
            }
        }
    }

    val pickImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            var added = 0
            change(after = { scope.launch { snackbar.showSnackbar("Imported $added transactions.") } }) {
                val text = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.reader().readText() }
                added = ledger.importHistory(LedgerImport.parse(text))
            }
        }
    }
    var canPopUp by remember { mutableStateOf(PaymentPrompt.canPopUp(context)) }
    var canNotify by remember { mutableStateOf(PaymentPrompt.canNotify(context)) }
    LifecycleResumeEffect(context) {
        canPopUp = PaymentPrompt.canPopUp(context)
        canNotify = PaymentPrompt.canNotify(context)
        onPauseOrDispose {}
    }
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        canNotify = PaymentPrompt.canNotify(context)
        if (!canNotify) context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }

    LaunchedEffect(ledger) { withContext(Dispatchers.IO) { ledger.refresh() } }

    val today = LocalDate.now()
    val month = YearMonth.from(today)
    val reviewCount = remember(transactions) { transactions.count { it.needsReview } }
    val cashFlow = remember(transactions, month) { monthlyCashFlow(transactions, month) }
    val groups = remember(transactions, search, filter, accountFilter) {
        val query = search.trim()
        transactions.filter { entry ->
            val details = entry.details
            val matchesFilter = when (filter) {
                Filter.ALL -> true
                Filter.EXPENSE -> details.direction == Direction.EXPENSE
                Filter.INCOME -> details.direction == Direction.INCOME
                Filter.TRANSFER -> details.direction == Direction.TRANSFER
                Filter.REVIEW -> entry.needsReview
            }
            val matchesAccount = accountFilter == null || details.accountId == accountFilter ||
                details.destinationId == accountFilter
            matchesFilter && matchesAccount && listOf(details.party, details.note, details.category.label, details.notes)
                .plus(details.tags).any { it.contains(query, ignoreCase = true) }
        }.groupBy { localDate(it.details.time) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { sheet = "add" },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Add", fontWeight = FontWeight.SemiBold) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(18.dp),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 96.dp),
        ) {
            item(key = "header") {
                LedgerHeader(
                    smsEnabled,
                    enableSms = { askForSms.launch(Manifest.permission.RECEIVE_SMS) },
                    showAccounts = { sheet = "accounts" },
                )
                Spacer(Modifier.height(16.dp))
                if (!canPopUp) SetupPrompt("Show a popup after each payment",
                    "Allow M³ to display over other apps, so you can add a category and note straight away.") {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null)))
                } else if (!canNotify) SetupPrompt("Allow payment notifications",
                    "They’re a backup for when the popup can’t appear, such as while the phone is locked.") {
                    if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
                CashFlowCard(month, cashFlow)
                if (reviewCount > 0) {
                    Spacer(Modifier.height(12.dp))
                    ReviewShortcut(reviewCount) {
                        search = ""
                        accountFilter = null
                        filter = Filter.REVIEW
                    }
                }
                Spacer(Modifier.height(23.dp))
                Text(
                    "Transactions",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search name, category, note or tag") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = if (search.isEmpty()) null else {
                        { IconButton(onClick = { search = "" }) { Icon(Icons.Filled.Close, "Clear search") } }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(5.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    for (choice in Filter.entries) {
                        FilterChip(
                            selected = filter == choice,
                            onClick = { filter = choice },
                            label = { Text(choice.label) },
                            shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        )
                    }
                }
                if (snapshot.accounts.isNotEmpty()) {
                    TextButton(onClick = { sheet = "accountFilter" }) {
                        Text(snapshot.accounts.firstOrNull { it.id == accountFilter }?.name ?: "All accounts")
                    }
                }
            }

            if (groups.isEmpty()) {
                item(key = "empty") {
                    val emptyMessage = when {
                        search.isNotBlank() -> "No matching transactions"
                        filter == Filter.REVIEW -> "You’re all caught up"
                        filter == Filter.EXPENSE -> "No expenses yet"
                        filter == Filter.INCOME -> "No income yet"
                        else -> "No transactions yet"
                    }
                    val detail = when {
                        search.isNotBlank() -> "Try another name or category."
                        filter == Filter.REVIEW -> "Entries missing a category or an account will appear here."
                        filter != Filter.ALL -> null
                        smsEnabled -> "Kotak UPI alerts and manual entries will appear here."
                        else -> "Tap Add to record your first transaction."
                    }
                    EmptyLedger(emptyMessage, detail)
                }
            }

            groups.forEach { (date, entries) ->
                item(key = date.toString()) { DateHeading(date, today) }
                items(entries, key = { it.id }) { entry ->
                    TransactionRow(entry, snapshot.accounts) {
                        selectedId = entry.id
                        sheet = "details"
                    }
                }
            }
        }
    }

    val selected = transactions.firstOrNull { it.id == selectedId }
    fun startAccountEditor(from: String, id: Long? = null) {
        accountEditorFrom = from
        accountEditorId = id
        sheet = "accountEditor"
    }

    when (sheet) {
        "add" -> EntryEditorSheet(null, snapshot, addRound, { sheet = null }) { details, again ->
            change(after = { if (again) addRound++ else sheet = null }) { ledger.save(null, details, useLearnedCategory = true) }
        }
        "details" -> selected?.let { entry ->
            val suggestions = remember(entry, snapshot) {
                rankCategories(entry.details, transactions, snapshot.options, entry.id)
            }
            DetailsSheet(
                entry, snapshot.accounts, suggestions, onDismiss = { sheet = null },
                onCategory = { category ->
                    change(after = { sheet = null }) { ledger.categorize(entry.id, category) }
                },
                onAssign = { sheet = "assign" },
                onEdit = { sheet = "edit" },
                onTransfer = { sheet = "transfer" },
                onAddReceipt = {
                    receiptTarget = entry.id
                    pickReceipt.launch(arrayOf("image/*"))
                },
                onViewReceipt = { previewId = it.id; sheet = "preview" },
                onRemoveReceipt = { removingReceiptId = it.id; sheet = null },
                onDelete = { deletingId = entry.id; sheet = null },
            )
        }
        "edit" -> selected?.let { entry ->
            EntryEditorSheet(entry, snapshot, 0, { sheet = "details" }) { details, _ ->
                change(after = { sheet = "details" }) { ledger.save(entry.id, details) }
            }
        }
        "assign" -> selected?.let { entry ->
            AssignAccountSheet(entry, snapshot.accounts, { sheet = "details" }, { startAccountEditor("assign") }) { id, remember ->
                change(after = { sheet = "details" }) { ledger.assignAccount(entry.id, id, remember) }
            }
        }
        "transfer" -> selected?.let { entry ->
            TransferSheet(entry, snapshot.accounts, matchingAlerts(entry, transactions), { sheet = "details" }) { from, to, match ->
                change(after = { sheet = "details" }) { ledger.makeTransfer(entry.id, from, to, match) }
            }
        }
        "accounts" -> AccountsSheet(snapshot, { sheet = null }, { startAccountEditor("accounts") },
            onEdit = { startAccountEditor("accounts", it.id) },
            onImport = { sheet = null; pickImport.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
        )
        "accountEditor" -> {
            val account = snapshot.accounts.firstOrNull { it.id == accountEditorId }
            AccountEditorSheet(
                account, onDismiss = { sheet = accountEditorFrom },
                onSave = { name, type, opening, date ->
                    change(after = { sheet = accountEditorFrom }) {
                        ledger.saveAccount(account?.id, name, type, opening, date)
                    }
                },
                onArchive = account?.let {
                    { archived -> change(after = { sheet = accountEditorFrom }) { ledger.archive(it.id, archived) } }
                },
            )
        }
        "accountFilter" -> LedgerSheet("Filter by account", { sheet = null }) {
            TextButton(onClick = { accountFilter = null; sheet = null }) { Text("All accounts") }
            for (account in snapshot.accounts) {
                TextButton(onClick = { accountFilter = account.id; sheet = null }) { Text(account.name) }
            }
        }
        "preview" -> selected?.receipts?.firstOrNull { it.id == previewId }?.let {
            ReceiptPreview(it, files, onDismiss = { sheet = "details"; previewId = null })
        }
    }

    removingReceiptId?.let { receiptId ->
        AlertDialog(
            onDismissRequest = { removingReceiptId = null; sheet = "details" },
            title = { Text("Remove receipt?") },
            confirmButton = {
                TextButton(onClick = {
                    removingReceiptId = null
                    if (selected != null) change(after = { sheet = "details" }) {
                        if (ledger.removeReceipt(selected.id, receiptId)) files.delete(receiptId)
                    }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removingReceiptId = null; sheet = "details" }) { Text("Cancel") } },
        )
    }
    deletingId?.let { id ->
        AlertDialog(
            onDismissRequest = { deletingId = null; sheet = "details" },
            title = { Text("Delete transaction?") },
            confirmButton = {
                TextButton(onClick = {
                    deletingId = null
                    change(after = { selectedId = null }) { ledger.delete(id).forEach { files.delete(it.id) } }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deletingId = null; sheet = "details" }) { Text("Cancel") } },
        )
    }
    changeError?.let { message ->
        AlertDialog(
            onDismissRequest = { changeError = null },
            title = { Text("Change failed") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { changeError = null }) { Text("OK") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LedgerHeader(smsEnabled: Boolean, enableSms: () -> Unit, showAccounts: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(12.dp), color = cashInk, contentColor = cashLime) {
                Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                    Text("M³", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                }
            }
            Text("Ledger", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        Column(horizontalAlignment = Alignment.End) {
            TextButton(onClick = showAccounts) { Text("Accounts") }
            if (smsEnabled) {
                Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Row(
                    Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.onSecondaryContainer, CircleShape))
                    Text("Kotak SMS on", style = MaterialTheme.typography.labelMedium)
                }
            }
            } else {
                TextButton(onClick = enableSms) { Text("Enable Kotak SMS") }
            }
        }
    }
}

internal data class CashFlow(val income: BigDecimal, val expenses: BigDecimal) {
    val net: BigDecimal get() = income - expenses
}

internal fun monthlyCashFlow(entries: List<Transaction>, month: YearMonth): CashFlow {
    var income = BigDecimal.ZERO
    var expenses = BigDecimal.ZERO
    for ((_, entry) in entries) {
        if (YearMonth.from(localDate(entry.time)) != month) continue
        val amount = BigDecimal.valueOf(entry.paise, 2)
        when (entry.direction) {
            Direction.INCOME -> income += amount
            Direction.EXPENSE -> expenses += amount
            Direction.TRANSFER -> Unit
        }
    }
    return CashFlow(income, expenses)
}

@Composable
private fun CashFlowCard(month: YearMonth, cashFlow: CashFlow) {
    val labelColor = Color(0xFFE4DBEE)
    Surface(shape = RoundedCornerShape(24.dp), color = cashInk, contentColor = Color.White) {
        Box(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(cashInk, cashPlum)))) {
            Canvas(Modifier.matchParentSize()) {
                val center = Offset(size.width * .96f, size.height * .24f)
                for (ring in 1..3) {
                    drawCircle(
                        color = cashLilac.copy(alpha = .16f),
                        radius = size.minDimension * (.24f + ring * .12f),
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
            Column(Modifier.fillMaxWidth().padding(19.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("NET CASH FLOW", color = labelColor, style = MaterialTheme.typography.labelMedium)
                    Surface(
                        shape = CircleShape,
                        color = cashInk,
                        contentColor = labelColor,
                    ) {
                        Text(
                            month.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)),
                            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                Text(
                    formatInr(cashFlow.net),
                    style = MaterialTheme.typography.headlineLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(15.dp))
                HorizontalDivider(color = colorOnCashCard)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CashMetric("Money in", cashFlow.income, cashLime, Modifier.weight(1f))
                    CashMetric("Money out", cashFlow.expenses, cashLilac, Modifier.weight(1f))
                }
            }
        }
    }
}

private val colorOnCashCard = Color.White.copy(alpha = .19f)

@Composable
private fun CashMetric(label: String, amount: BigDecimal, color: Color, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(6.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.labelMedium, color = color)
        }
        Text(
            formatInr(amount),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun SetupPrompt(title: String, detail: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = RoundedCornerShape(17.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(Modifier.padding(14.dp), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
        }
    }
}

@Composable
private fun ReviewShortcut(count: Int, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(17.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                contentColor = MaterialTheme.colorScheme.tertiaryContainer,
            ) {
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                    Text(if (count > 99) "99+" else count.toString(), style = MaterialTheme.typography.labelMedium)
                }
            }
            Text("Needs review", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Open review")
        }
    }
}

@Composable
private fun DateHeading(date: LocalDate, today: LocalDate) {
    val dateLabel = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "EEE, d MMM" else "d MMM yyyy"))
    }
    Text(
        dateLabel,
        Modifier.padding(top = 14.dp, bottom = 4.dp, start = 1.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun TransactionRow(entry: Transaction, accounts: List<Account>, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val details = entry.details
    val income = details.direction == Direction.INCOME
    val transfer = details.direction == Direction.TRANSFER
    val account = accounts.firstOrNull { it.id == details.accountId }?.name
    val destination = accounts.firstOrNull { it.id == details.destinationId }?.name
    val label = when {
        transfer -> "$account → $destination"
        entry.needsAccount && entry.needsCategory -> "Needs account and category"
        entry.needsAccount -> "Needs account"
        entry.needsCategory -> "Needs a category"
        else -> listOfNotNull(details.category.label, details.party.takeIf { it.isNotBlank() && it != details.title } ?: account).joinToString(" · ")
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        color = colors.surface,
        shape = RoundedCornerShape(17.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (income) colors.secondaryContainer else colors.primaryContainer,
                contentColor = if (income) colors.onSecondaryContainer else colors.onPrimaryContainer,
            ) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    Text(if (transfer) "↔" else if (income) "↙" else "↗", fontSize = 20.sp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    details.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    label,
                    color = if (entry.needsReview) colors.onTertiaryContainer else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                signedAmount(details),
                color = if (income) colors.onSecondaryContainer else colors.onSurface,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun EmptyLedger(title: String, detail: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (detail != null) {
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

internal fun formatInr(amount: BigDecimal): String =
    NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).apply {
        minimumFractionDigits = if (amount.stripTrailingZeros().scale() <= 0) 0 else 2
        maximumFractionDigits = 2
    }.format(amount)

internal fun signedAmount(entry: EntryDetails): String {
    val sign = when (entry.direction) {
        Direction.INCOME -> "+"
        Direction.EXPENSE -> "−"
        Direction.TRANSFER -> ""
    }
    return sign + formatInr(BigDecimal.valueOf(entry.paise, 2))
}
