package dev.m3.tracker

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.Executors

private enum class Kind(val account: AccountType?) { SPENDING(null), FRIEND(AccountType.DEBT), SAVINGS(AccountType.SAVINGS) }

private const val MOVE_ON_MILLIS = 5_000L
private val shape = RoundedCornerShape(12.dp)

// Outlives the card, so a note typed just before it closes is still written, in order.
private val noteWriter = Executors.newSingleThreadExecutor()

private class Tile(
    val label: String, val icon: ImageVector, val hint: String? = null, val best: Boolean = false, val pick: () -> Unit,
)

/** One saved payment. A tap on a tile finishes it, and leaving at any point loses nothing. */
@Composable
internal fun PaymentCard(
    ledger: Ledger, entry: Transaction, alertKey: String, snapshot: LedgerSnapshot, waiting: Int, onClose: () -> Unit,
) {
    val details = entry.details
    val alert = entry.alerts.first { it.key == alertKey }
    // The entry's own direction changes when it becomes a transfer; the alert's does not.
    val received = alert.direction == Direction.INCOME
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val ranking = remember(entry.id) {
        rankCategories(details.copy(direction = alert.direction), snapshot.transactions, snapshot.options, entry.id)
    }
    val usual = snapshot.accounts.firstOrNull { it.id == snapshot.payeeAccounts[counterpartyKey(details.party)] }
        ?: snapshot.accounts.firstOrNull {
            it.type in setOf(AccountType.DEBT, AccountType.SAVINGS) && !it.archived && details.category.name.isBlank() &&
                it.name.equals(tidyName(details.party), ignoreCase = true)
        }
    var kind by rememberSaveable { mutableStateOf(Kind.entries.firstOrNull { it.account == usual?.type } ?: Kind.SPENDING) }
    var saved by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf(details.note) }
    var written by rememberSaveable { mutableStateOf(details.note) }
    var account by rememberSaveable { mutableStateOf<Long?>(null) }
    var bankName by rememberSaveable { mutableStateOf("Kotak Bank") }
    var adding by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    rememberSaveable { ledger.forgetUndo(alertKey); true }
    // The card can appear under a finger that was tapping another app.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(500); ready = true }
    val enabled = ready && !saving

    fun flush() {
        val text = note
        if (text == written) return
        written = text
        val id = entry.id
        noteWriter.execute { runCatching { ledger.setNote(id, alertKey, text) } }
    }
    LaunchedEffect(note) { delay(700); flush() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) flush() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); flush() }
    }
    fun close() {
        flush()
        onClose()
    }

    val screenReader = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    LaunchedEffect(saved, saving, focused, note, error) {
        if (saved && !saving && !focused && error == null && !screenReader.isTouchExplorationEnabled) {
            // Each touch starts the wait again.
            snapshotFlow { touches }.collectLatest {
                delay(MOVE_ON_MILLIS)
                close()
            }
        }
    }

    fun work(failure: String, action: suspend () -> Unit) {
        if (!enabled) return
        saving = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: IllegalArgumentException) {
                error = e.message?.takeUnless { it == "Failed requirement." } ?: failure
            } catch (_: Exception) {
                error = failure
            } finally {
                saving = false
            }
        }
    }

    val banks = snapshot.accounts.filter { !it.archived && it.type != AccountType.DEBT }
    /** [write] gets the bank account for a payment that has none yet, or null when it already has one. */
    fun save(write: (bank: Long?, note: String) -> Boolean) {
        var chosen: Long? = null
        var newName: String? = null
        if (details.accountId == null) {
            if (banks.isEmpty()) {
                newName = bankName.trim()
                if (newName.isEmpty()) {
                    error = "Name your bank account first."
                    return
                }
            } else {
                chosen = account
                if (chosen == null) {
                    error = "Choose the bank account first."
                    return
                }
            }
        }
        val text = note
        work("Couldn’t save. Try again.") {
            val done = withContext(Dispatchers.IO) { write(chosen ?: newName?.let(ledger::bankAccount), text) }
            if (done) {
                written = text
                adding = false
                focus.clearFocus()
                saved = true
            } else close()
        }
    }
    fun saveCategory(category: Category) = save { bank, text ->
        ledger.completePayment(entry.id, alertKey, category, text, bank)
    }
    fun saveTransfer(name: String, type: AccountType) {
        val own = details.accountId
        save { bank, text -> ledger.completeAsTransfer(entry.id, alertKey, checkNotNull(own ?: bank), name, type, text) }
    }

    val current = details.category.takeIf { it.name.isNotBlank() }
    val names = (listOfNotNull(current?.name) + ranking.names).distinct()
    val tiles = when (kind) {
        Kind.SPENDING -> {
            val top = current?.name ?: ranking.best?.name
            (listOfNotNull(top) + names).distinct().map { name ->
                Tile(categoryLabel(name), categoryIcon(name), best = name == top,
                    hint = if (name != top) null else if (current != null) "Already set" else "Best guess") {
                    saveCategory(current?.takeIf { it.name == name } ?: ranking.bestIn(name))
                }
            }
        }
        else -> {
            val type = checkNotNull(kind.account)
            val lastUsed = HashMap<Long?, Long>()
            for ((_, past) in snapshot.transactions) if (past.direction == Direction.TRANSFER) {
                for (id in listOf(past.accountId, past.destinationId)) lastUsed.merge(id, past.time, ::maxOf)
            }
            snapshot.accounts.filter { it.type == type && (!it.archived || it.id == usual?.id) }
                .sortedWith(compareByDescending<Account> { it.id == usual?.id }.thenByDescending { lastUsed[it.id] ?: 0 })
                .map { other ->
                    Tile(other.name, if (type == AccountType.DEBT) LedgerIcons.People else LedgerIcons.Savings,
                        best = other.id == usual?.id, hint = "Usual".takeIf { other.id == usual?.id }) {
                        saveTransfer(other.name, type)
                    }
                }
        }
    }
    val newTile = Tile(
        when (kind) {
            Kind.SPENDING -> "New category"
            Kind.FRIEND -> "New friend"
            Kind.SAVINGS -> "New savings account"
        },
        LedgerIcons.Add,
    ) { adding = true }

    BackHandler(onBack = ::close)
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        touches++
                    }
                }
            }
            .clickable(remember { MutableInteractionSource() }, indication = null, enabled = ready, onClickLabel = "Decide later",
                onClick = ::close)
            .statusBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null) { focus.clearFocus() },
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            color = colors.surface,
            contentColor = colors.onSurface,
        ) {
            Column(
                Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        if (waiting > 0) Text("$waiting more waiting", style = MaterialTheme.typography.labelLarge,
                            color = colors.primary)
                        val amount = formatInr(BigDecimal.valueOf(details.paise, 2))
                        Text(if (received) "+$amount" else amount, style = MaterialTheme.typography.displaySmall,
                            color = if (received) MaterialTheme.ledger.income else colors.onSurface)
                        Text(details.party.ifBlank { if (AlertSource.ofKey(alertKey) == AlertSource.HAND) "Added by you" else "Unknown payee" }, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val bank = snapshot.accounts.firstOrNull {
                            it.id == if (received && details.direction == Direction.TRANSFER) details.destinationId else details.accountId
                        }
                        Text(
                            listOfNotNull(paidAt(details.time), listOfNotNull(bank?.name, entry.suffix?.let { "••$it" })
                                .joinToString(" ").ifEmpty { null }).joinToString(", "),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        )
                    }
                    Surface(::close, Modifier.size(48.dp), enabled = ready, shape = shape, color = colors.surfaceContainerHigh) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(LedgerIcons.Close, if (saved) "Close" else "Decide later")
                        }
                    }
                }
                CardField(
                    note, { note = it }, "Add a note", Modifier.onFocusChanged { focused = it.isFocused },
                    onDone = { focus.clearFocus() },
                )
                error?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error)
                }
                if (saved) {
                    SavedPanel(entry, received, snapshot, ranking, enabled,
                        onUndo = {
                            work("Couldn’t undo. Change it in M³.") {
                                val before = withContext(Dispatchers.IO) {
                                    ledger.beforeSave(alertKey)?.takeIf { ledger.undoPayment(it, alertKey) }
                                }
                                checkNotNull(before)
                                written = before.details.note
                                account = null
                                saved = false
                            }
                        },
                        onSubcategory = { subcategory ->
                            val text = note
                            work("Couldn’t save. Try again.") {
                                val done = withContext(Dispatchers.IO) {
                                    ledger.completePayment(entry.id, alertKey,
                                        Category(details.category.name, subcategory), text, null)
                                }
                                if (done) written = text else close()
                            }
                        },
                    )
                    Button(
                        ::close, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = ready, shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.ledger.accent, contentColor = MaterialTheme.ledger.onAccent,
                        ),
                    ) { Text("Done") }
                } else {
                    if (details.accountId == null) {
                        if (banks.isEmpty()) {
                            Text("Name the bank account these payments come from", style = MaterialTheme.typography.labelLarge)
                            CardField(bankName, { bankName = it }, "Bank account name", onDone = { focus.clearFocus() })
                        } else BankChoice(banks, account) { account = it; error = null }
                    }
                    KindSwitch(kind, received) { kind = it; adding = false; error = null }
                    if (!adding) Text(
                        when {
                            kind == Kind.SPENDING -> if (received) "Tap what it was to save it" else "Tap where it went to save it"
                            kind == Kind.SAVINGS -> "Tap the savings account"
                            received -> "Tap who sent it"
                            else -> "Tap who you sent it to"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (!adding) TileGrid(tiles + newTile, enabled)
                    else if (kind == Kind.SPENDING) NewCategory(enabled, onCancel = { adding = false }) {
                        saveCategory(it.copy(name = storedName(names, it.name)))
                    }
                    else NewAccount(
                        if (kind == Kind.FRIEND) "Friend’s name" else "Savings account name", tidyName(details.party), enabled,
                        onCancel = { adding = false },
                    ) { saveTransfer(it, checkNotNull(kind.account)) }
                }
            }
        }
    }
}

internal fun paidAt(time: Long): String {
    val paid = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(paid)
    return if (paid.toLocalDate() == LocalDate.now()) clock else "${DateTimeFormatter.ofPattern("d MMM").format(paid)}, $clock"
}

/** Payee names arrive in capitals or as UPI ids; a friend's account should read like a name. */
internal fun tidyName(party: String): String {
    val name = (if ('@' in party) party.substringBefore('@').replace('.', ' ').replace('_', ' ') else party).trim()
    if (name.any(Char::isLowerCase) && name.any(Char::isUpperCase)) return name
    return name.lowercase().split(' ').filter(String::isNotEmpty)
        .joinToString(" ") { word -> word.replaceFirstChar(Char::titlecase) }
}

@Composable
private fun CardField(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, onDone: () -> Unit,
) {
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    TextField(
        value, onChange,
        modifier.fillMaxWidth().heightIn(min = 54.dp).onPreviewKeyEvent { event ->
            // Handled whole on a physical keyboard: once the field loses focus, the rest of the press would close the card.
            val enter = event.key == Key.Enter || event.key == Key.NumPadEnter
            if (enter && event.type == KeyEventType.KeyUp) onDone()
            enter
        },
        placeholder = { Text(hint) }, singleLine = true,
        shape = shape,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = container, unfocusedContainerColor = container,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BankChoice(banks: List<Account>, selected: Long?, onSelect: (Long) -> Unit) {
    Column {
        Text("Which bank account? M³ will remember it.", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (bank in banks) Chip(bank.name, bank.id == selected, enabled = true) { onSelect(bank.id) }
        }
    }
}

@Composable
internal fun Chip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected, onClick, label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        modifier = Modifier.heightIn(min = 48.dp), enabled = enabled, shape = shape,
        leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }) else null,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.ledger.accent, selectedLabelColor = MaterialTheme.ledger.onAccent,
            selectedLeadingIconColor = MaterialTheme.ledger.onAccent,
        ),
    )
}

@Composable
private fun KindSwitch(selected: Kind, received: Boolean, onSelect: (Kind) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(colors.surfaceContainerHigh, shape).padding(3.dp)
            .selectableGroup(),
    ) {
        for (kind in Kind.entries) {
            val chosen = kind == selected
            Box(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                    .background(if (chosen) colors.onSurface else Color.Transparent, RoundedCornerShape(10.dp))
                    .selectable(chosen, role = Role.Tab) { onSelect(kind) }
                    .padding(4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when (kind) {
                        Kind.SPENDING -> if (received) "Income" else "Spending"
                        Kind.FRIEND -> "Friend"
                        Kind.SAVINGS -> "Savings"
                    },
                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    color = if (chosen) colors.surface else colors.onSurface,
                )
            }
        }
    }
}

@Composable
private fun TileGrid(tiles: List<Tile>, enabled: Boolean) {
    // Three narrow columns would break words apart at very large text sizes.
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 2 else 3
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in tiles.chunked(columns)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(6.dp)) {
                for (tile in row) Surface(
                    tile.pick, Modifier.weight(1f).fillMaxHeight().heightIn(min = 80.dp), enabled = enabled, shape = shape,
                    color = if (tile.best) MaterialTheme.ledger.accent else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (tile.best) MaterialTheme.ledger.onAccent else MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(Modifier.padding(10.dp), Arrangement.SpaceBetween) {
                        Icon(tile.icon, null, Modifier.size(26.dp))
                        Column(Modifier.padding(top = 8.dp)) {
                            Text(tile.label, style = MaterialTheme.typography.labelLarge)
                            tile.hint?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun NewCategory(enabled: Boolean, onCancel: () -> Unit, onSave: (Category) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var subcategory by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    CardField(name, { name = it }, "Category name", onDone = { focus.clearFocus() })
    CardField(subcategory, { subcategory = it }, "Subcategory (optional)", onDone = { focus.clearFocus() })
    FormButtons(enabled && name.isNotBlank(), onCancel) { onSave(Category(name.trim(), subcategory.trim())) }
}

@Composable
private fun NewAccount(hint: String, initial: String, enabled: Boolean, onCancel: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    val focus = LocalFocusManager.current
    CardField(name, { name = it }, hint, onDone = { focus.clearFocus() })
    FormButtons(enabled && name.isNotBlank(), onCancel) { onSave(name.trim()) }
}

@Composable
private fun FormButtons(canSave: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        TextButton(onCancel, Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        Button(
            onSave, Modifier.weight(1f).heightIn(min = 52.dp), enabled = canSave, shape = shape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.ledger.accent, contentColor = MaterialTheme.ledger.onAccent,
            ),
        ) { Text("Save") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedPanel(
    entry: Transaction, received: Boolean, snapshot: LedgerSnapshot, ranking: CategoryRanking, enabled: Boolean,
    onUndo: () -> Unit, onSubcategory: (String) -> Unit,
) {
    val details = entry.details
    val transfer = details.direction == Direction.TRANSFER
    val title = if (transfer) {
        val other = if (received) details.accountId else details.destinationId
        "Saved ${if (received) "from" else "to"} ${snapshot.accounts.firstOrNull { it.id == other }?.name.orEmpty()}"
    } else "Saved to ${categoryLabel(details.category.name)}"
    Surface(Modifier.fillMaxWidth(), shape = shape, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium)
                TextButton(onUndo, Modifier.heightIn(min = 48.dp), enabled = enabled) { Text("Undo") }
            }
            if (!transfer) {
                val chosen = details.category.subcategory
                val subcategories = (ranking.subcategories(details.category.name) + chosen)
                    .filter(String::isNotBlank).distinctBy { it.lowercase() }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (subcategory in subcategories) {
                        val selected = subcategory.equals(chosen, ignoreCase = true)
                        Chip(subcategory, selected, enabled) { onSubcategory(if (selected) "" else subcategory) }
                    }
                }
            }
        }
    }
}
