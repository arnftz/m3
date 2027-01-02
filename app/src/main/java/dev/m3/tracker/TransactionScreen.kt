package dev.m3.tracker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", LedgerIcons.Home), PAYMENTS("Payments", LedgerIcons.Payments),
    SPENDING("Insights", LedgerIcons.Spending), ACCOUNTS("Accounts", LedgerIcons.Accounts)
}

@Composable
internal fun TransactionScreen(
    ledger: Ledger, smsInitiallyEnabled: Boolean, openBudgets: Boolean = false, onBudgetsOpened: () -> Unit = {},
) {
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
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var calendar by rememberSaveable { mutableStateOf(false) }
    // Full pages opened from a tab.
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    var pageAccount by rememberSaveable { mutableStateOf<Long?>(null) }
    var pageOuting by rememberSaveable { mutableStateOf<Long?>(null) }
    // A friend opened from an outing goes back to it.
    var behind by rememberSaveable { mutableStateOf<String?>(null) }
    var groupFrom by rememberSaveable { mutableStateOf<Long?>(null) }
    var budgetCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var insightView by rememberSaveable { mutableStateOf(InsightView.CASH_FLOW) }
    val display = remember(context) { context.getSharedPreferences("display", Context.MODE_PRIVATE) }
    var hidden by remember { mutableStateOf(display.getBoolean("hide_balances", false)) }
    val onHide = { hide: Boolean ->
        hidden = hide
        display.edit().putBoolean("hide_balances", hide).apply()
    }
    var focusSearch by rememberSaveable { mutableStateOf(false) }
    // Null follows the current month, so the app moves on by itself when a new month starts.
    var pickedMonth by rememberSaveable { mutableStateOf<String?>(null) }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var accountEditorFrom by rememberSaveable { mutableStateOf<String?>(null) }
    var accountEditorId by rememberSaveable { mutableStateOf<Long?>(null) }
    var accountFilter by rememberSaveable { mutableStateOf<Long?>(null) }
    var checkAccountId by rememberSaveable { mutableStateOf<Long?>(null) }
    var checkCompared by rememberSaveable { mutableStateOf(false) }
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
    fun startAccountEditor(from: String?, id: Long? = null) {
        accountEditorFrom = from
        accountEditorId = id
        sheet = "accountEditor"
    }

    fun startCheck(id: Long) {
        checkAccountId = id
        checkCompared = false
        sheet = "checkBalance"
    }

    var canPopUp by remember { mutableStateOf(PaymentPrompt.canPopUp(context)) }
    var canNotify by remember { mutableStateOf(PaymentPrompt.canNotify(context)) }
    var readsApps by remember { mutableStateOf(PaymentAlertListener.isOn(context)) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(context) {
        canPopUp = PaymentPrompt.canPopUp(context)
        canNotify = PaymentPrompt.canNotify(context)
        readsApps = PaymentAlertListener.isOn(context)
        PaymentAlertListener.wake(context)
        smsEnabled = context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        today = LocalDate.now()
        onPauseOrDispose {}
    }
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        canNotify = PaymentPrompt.canNotify(context)
        if (!canNotify) context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }

    LaunchedEffect(ledger) { withContext(Dispatchers.IO) { ledger.refresh(); backUpIfDue(context.applicationContext, ledger) } }
    // Apart from the backup, so a failure in one does not stop the other.
    LaunchedEffect(ledger) { withContext(Dispatchers.IO) { RecurringReminder.schedule(context.applicationContext) } }

    // The app can stay open past midnight, and every new payment is a good moment to look at the date.
    LaunchedEffect(snapshot) { today = LocalDate.now() }

    val month = pickedMonth?.let(YearMonth::parse)?.takeIf { it <= YearMonth.from(today) } ?: YearMonth.from(today)
    val onMonth = { chosen: YearMonth -> pickedMonth = chosen.takeIf { it < YearMonth.from(today) }?.toString() }
    val open = { entry: Transaction ->
        selectedId = entry.id
        sheet = "details"
    }
    fun showPayments(account: Long?, only: Filter) {
        search = ""
        filter = only
        accountFilter = account
        calendar = false
        page = null
        behind = null
        tab = Tab.PAYMENTS
    }
    fun showInsights(view: InsightView) {
        pickedMonth = null
        insightView = view
        page = null
        behind = null
        tab = Tab.SPENDING
    }
    LaunchedEffect(openBudgets) {
        if (openBudgets) {
            sheet = null
            showInsights(InsightView.BUDGETS)
            onBudgetsOpened()
        }
    }
    fun editBudget(category: String?) {
        budgetCategory = category
        page = "budget"
    }
    fun saveBudget(name: String, paise: Long) = change(after = { if (page == "budget") page = null }) {
        BudgetAlerts.saved(context.applicationContext, ledger.setBudget(name, paise))
    }
    fun removeBudget(name: String) = change(after = { if (page == "budget") page = null }) {
        ledger.removeBudget(name)
        BudgetAlerts.saved(context.applicationContext, name)
    }
    fun sort() {
        val payments = transactions.filter { it.needsReview }
            .mapNotNull { entry -> entry.alerts.firstOrNull()?.let { PendingPayment(entry.id, it.key) } }
        // Only entries typed by hand have no alert; the list can finish those.
        if (payments.isEmpty()) showPayments(null, Filter.REVIEW)
        else context.startActivity(PaymentPopupActivity.intent(context, payments, review = true))
    }
    val setup = when {
        !smsEnabled -> SetupStep("Turn on Kotak SMS", "So UPI payments are recorded for you.", "Turn on") {
            askForSms.launch(Manifest.permission.RECEIVE_SMS)
        }
        !canPopUp -> SetupStep("Show a popup after each payment", "Allow M³ to display over other apps.", "Allow") {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", context.packageName, null)))
        }
        !canNotify -> SetupStep("Allow notifications", "A backup for when the popup can’t appear.", "Allow") {
            if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        !readsApps -> SetupStep("Hear about payments sooner", "Let M³ read Google Pay and Kotak811 notifications.", "Turn on") {
            PaymentAlertListener.openSettings(context)
        }
        else -> null
    }

    fun saveRule(
        id: Long?, party: String, title: String, paise: Long, every: Every, anchor: LocalDate,
        active: Boolean = true, after: () -> Unit = {},
    ) = change(after) {
        ledger.saveRecurring(id, party, title, paise, every, anchor, active)
        RecurringReminder.schedule(context.applicationContext)
    }
    fun stopRule(id: Long, after: () -> Unit = {}) = change(after) {
        ledger.setRecurringActive(id, false)
        RecurringReminder.schedule(context.applicationContext)
    }

    fun closePage() {
        page = behind
        behind = null
    }
    val tabStates = rememberSaveableStateHolder()
    val openOuting = { id: Long ->
        sheet = null
        // Opens at the top, where the total is. Coming back from a friend keeps its place.
        tabStates.removeState("outing:$id")
        pageOuting = id
        behind = null
        page = "outing"
    }
    /** Starts a new group from [entry], or changes the open one when it is null. */
    fun pickForOuting(entry: Transaction?) {
        sheet = null
        groupFrom = entry?.id
        behind = if (entry == null) "outing" else null
        page = "group"
    }
    BackHandler(page != null || tab != Tab.HOME) { if (page != null) closePage() else tab = Tab.HOME }
    // A group ends with its last payment.
    LaunchedEffect(page, snapshot) {
        if (page == "outing" && snapshot.loaded && snapshot.outings.none { it.id == pageOuting }) closePage()
    }
    val importHistory = { pickImport.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }
    val showMessage = { message: String -> scope.launch { snackbar.showSnackbar(message) }; Unit }

    CompositionLocalProvider(LocalBalancesHidden provides hidden) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (page != "settings" && page != "budget" && page != "group") {
                    BottomBar(tab, onTab = { page = null; behind = null; tab = it }, onAdd = { sheet = "add" })
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                val shown: Any = when (page) {
                    "account" -> "account:$pageAccount"
                    "outing" -> "outing:$pageOuting"
                    else -> page ?: tab
                }
                if (page == "budget") {
                    BudgetEditor(
                        snapshot, today, budgetCategory, onEdit = ::editBudget, onBack = { page = null },
                        onSave = ::saveBudget, onRemove = ::removeBudget,
                    )
                } else if (page == "group") {
                    // Waits for the ledger after a restart, so the ticks start from real payments.
                    val outing = snapshot.outings.firstOrNull { it.id == pageOuting }.takeIf { groupFrom == null }
                    if (snapshot.loaded) OutingPicker(snapshot, today, outing, groupFrom, onClose = ::closePage) { name, entries ->
                        var saved = 0L
                        change(after = { openOuting(saved) }) { saved = ledger.saveOuting(outing?.id, name, entries) }
                    }
                } else tabStates.SaveableStateProvider(shown) {
                    if (page == "settings") SettingsScreen(
                        ledger, smsEnabled, canPopUp, onBack = { page = null },
                        onSms = {
                            if (smsEnabled) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)))
                            else askForSms.launch(Manifest.permission.RECEIVE_SMS)
                        },
                        onPopup = {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.fromParts("package", context.packageName, null)))
                        },
                        onImport = importHistory, onMessage = showMessage,
                    ) else if (page == "outing") OutingPage(
                        snapshot, pageOuting, onBack = ::closePage, onEdit = { pickForOuting(null) },
                        onUngroup = { change(after = ::closePage) { ledger.removeOuting(it.id) } }, onOpen = open,
                        onFriend = { pageAccount = it.id; behind = "outing"; page = "account" },
                    ) else if (page == "account") AccountPage(
                        snapshot, pageAccount, today, onBack = ::closePage,
                        onEdit = { startAccountEditor(null, it.id) }, onCheck = { startCheck(it.id) },
                        // The count shown is this month's, so the list opens on this month.
                        onSeeAll = { pickedMonth = null; showPayments(it.id, Filter.ALL) }, onOpen = open,
                    ) else when (tab) {
                        Tab.HOME -> HomeScreen(
                            snapshot, today, setup, onHide,
                            onSetBalance = { account, paise -> change { ledger.checkBalance(account.id, paise) } },
                            onAccounts = { tab = Tab.ACCOUNTS },
                            onNewAccount = { startAccountEditor(null) },
                            onOwed = { sheet = "owed" },
                            onNoAccount = { showPayments(null, Filter.NO_ACCOUNT) },
                            onCashFlow = { showInsights(InsightView.CASH_FLOW) },
                            onScan = { context.startActivity(Intent(context, ScanActivity::class.java)) },
                            onSearch = { showPayments(null, Filter.ALL); focusSearch = true },
                            onSort = ::sort, onOpen = open, onOuting = openOuting, onGroup = ::pickForOuting,
                            onAllPayments = { chosen -> onMonth(chosen); showPayments(null, Filter.ALL) },
                            onBudgets = { showInsights(InsightView.BUDGETS) },
                            onRecurring = { sheet = "recurring" },
                            onRemind = { saveRule(null, it.party, it.title, it.paise, it.every, it.anchor) },
                            onDeclineRepeat = {
                                saveRule(null, it.party, it.title, it.paise, it.every, it.anchor, active = false)
                            },
                        )
                        Tab.PAYMENTS -> PaymentsScreen(
                            snapshot, month, today, search, filter, accountFilter, calendar, focusSearch, onMonth,
                            onSearch = { search = it }, onFilter = { filter = it },
                            onAccountFilter = { sheet = "accountFilter" }, onCalendar = { calendar = it },
                            onSearchFocused = { focusSearch = false }, onOpen = open,
                            onOuting = openOuting, onGroup = ::pickForOuting,
                        )
                        Tab.SPENDING -> InsightsScreen(
                            snapshot, month, today, insightView, onView = { insightView = it }, onMonth = onMonth,
                            onSort = ::sort, onOpen = open, onEditBudget = ::editBudget,
                        )
                        Tab.ACCOUNTS -> AccountsScreen(
                            snapshot, today, onHide,
                            onOpen = { pageAccount = it.id; page = "account" },
                            onCheck = { startCheck(it.id) },
                            onNew = { startAccountEditor(null) },
                            onSettings = { page = "settings" },
                        )
                    }
                }
            }
        }
    }

    val selected = transactions.firstOrNull { it.id == selectedId }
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
                outing = snapshot.outings.firstOrNull { it.id == entry.outing }?.name,
                onOuting = { if (entry.outing == null) pickForOuting(entry) else openOuting(entry.outing) },
                repeats = repeatsLabel(entry, snapshot.recurring),
                onRepeats = { sheet = "repeats" },
                refund = {
                    RefundSection(entry, transactions, onFind = { sheet = "refund" },
                        onLink = { purchase -> change { ledger.linkRefund(entry.id, purchase) } }, onOpen = open)
                },
                split = entry.isSplit(transactions),
                splitSection = {
                    SplitSection(entry, transactions, snapshot.accounts, onSplit = { sheet = "split" }) {
                        change(after = { selectedId = entry.splitOf ?: entry.id }) { ledger.unsplit(entry.id) }
                    }
                },
            )
        }
        "repeats" -> selected?.let { entry ->
            RepeatPaymentSheet(entry, snapshot.recurring, { sheet = "details" },
                onSave = { id, party, title, paise, every, anchor ->
                    saveRule(id, party, title, paise, every, anchor) { sheet = "details" }
                },
                onStop = { stopRule(it) { sheet = "details" } })
        }
        "recurring" -> RecurringSheet(snapshot, today, { sheet = null },
            onSave = { id, party, title, paise, every, anchor -> saveRule(id, party, title, paise, every, anchor) },
            onStop = { stopRule(it) })
        "refund" -> selected?.let { entry ->
            RefundSheet(entry, snapshot, { sheet = "details" }) { purchase ->
                change(after = { sheet = "details" }) { ledger.linkRefund(entry.id, purchase) }
            }
        }
        "split" -> selected?.let { entry ->
            SplitSheet(entry, snapshot, { sheet = "details" }) { parts ->
                // The other parts are written again, so the details return to the first one.
                change(after = { selectedId = entry.splitOf ?: entry.id; sheet = "details" }) { ledger.split(entry.id, parts) }
            }
        }
        "edit" -> selected?.let { entry ->
            EntryEditorSheet(entry, snapshot, 0, { sheet = "details" }, locked = entry.isSplit(transactions)) { details, _ ->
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
        "accountEditor" -> {
            val account = snapshot.accounts.firstOrNull { it.id == accountEditorId }
            AccountEditorSheet(
                account, onDismiss = { sheet = accountEditorFrom },
                onSave = { name, type, opening, date, goal, goalDate ->
                    change(after = { sheet = accountEditorFrom }) {
                        ledger.saveAccount(account?.id, name, type, opening, date, goal, goalDate)
                    }
                },
                onArchive = account?.let {
                    { archived -> change(after = { sheet = accountEditorFrom }) { ledger.archive(it.id, archived) } }
                },
            )
        }
        "checkBalance" -> snapshot.accounts.firstOrNull { it.id == checkAccountId }?.let { account ->
            CheckBalanceSheet(
                account, snapshot, today, checkCompared, onDismiss = { sheet = null },
                onCompare = { paise ->
                    change(after = { checkCompared = true }) { ledger.checkBalance(account.id, paise) }
                },
                onAddMissing = { checkCompared = true; sheet = "missing" },
                onAdjust = { check -> change(after = { checkCompared = true }) { ledger.adjustBalance(check.id) } },
                onOpen = open,
            )
        }
        "missing" -> snapshot.accounts.firstOrNull { it.id == checkAccountId }?.let { account ->
            latestCheck(account, snapshot.checks, transactions)?.let { result ->
                val prefill = EntryDetails(
                    result.difference.abs().movePointRight(2).longValueExact(),
                    if (result.difference.signum() < 0) Direction.INCOME else Direction.EXPENSE,
                    "", Category(), result.check.time - 1, account.id,
                )
                EntryEditorSheet(null, snapshot, 0, { sheet = "checkBalance" }, prefill) { details, _ ->
                    change(after = { sheet = "checkBalance" }) { ledger.save(null, details, useLearnedCategory = true) }
                }
            }
        }
        "owed" -> CompositionLocalProvider(LocalBalancesHidden provides hidden) {
            OwedSheet(snapshot, today, { sheet = null }) { sheet = null; behind = null; pageAccount = it.id; page = "account" }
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
        val parts = transactions.firstOrNull { it.id == id }?.let { splitGroup(it, transactions).size } ?: 0
        AlertDialog(
            onDismissRequest = { deletingId = null; sheet = "details" },
            title = { Text(if (parts > 0) "Delete whole payment?" else "Delete transaction?") },
            text = if (parts > 0) ({ Text("All $parts parts of this split payment will be deleted.") }) else null,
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

@Composable
private fun BottomBar(selected: Tab, onTab: (Tab) -> Unit, onAdd: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column {
            HorizontalDivider()
            Row(Modifier.navigationBarsPadding().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically) {
                @Composable
                fun item(tab: Tab) {
                    val chosen = tab == selected
                    val color = if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    Column(
                        Modifier.weight(1f).selectable(chosen, role = Role.Tab) { onTab(tab) }.heightIn(min = 64.dp)
                            .padding(horizontal = 2.dp, vertical = 8.dp),
                        Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                    ) {
                        Surface(shape = RoundedCornerShape(12.dp),
                            color = if (chosen) MaterialTheme.ledger.accentSoft else MaterialTheme.colorScheme.background) {
                            Icon(tab.icon, contentDescription = null, Modifier.padding(horizontal = 11.dp, vertical = 3.dp), color)
                        }
                        FitText(tab.label, color = color, style = MaterialTheme.typography.labelSmall
                            .copy(fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium))
                    }
                }
                item(Tab.HOME)
                item(Tab.PAYMENTS)
                Box(Modifier.weight(1f), Alignment.Center) {
                    Surface(
                        onClick = onAdd, shape = RoundedCornerShape(17.dp),
                        color = MaterialTheme.ledger.accent, contentColor = MaterialTheme.ledger.onAccent,
                    ) {
                        Box(Modifier.size(60.dp, 56.dp), Alignment.Center) {
                            Icon(LedgerIcons.AddPayment, "Add a payment", Modifier.size(28.dp))
                        }
                    }
                }
                item(Tab.SPENDING)
                item(Tab.ACCOUNTS)
            }
        }
    }
}
