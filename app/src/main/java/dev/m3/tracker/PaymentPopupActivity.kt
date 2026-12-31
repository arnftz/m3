package dev.m3.tracker

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A card over whatever app is open. The payment is already saved, so leaving it loses nothing. */
class PaymentPopupActivity : ComponentActivity() {
    private data class Pending(val id: Long, val key: String)

    private val queue = mutableStateListOf<Pending>()
    private var visible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val ids = savedInstanceState?.getLongArray(ENTRY_ID)
        val keys = savedInstanceState?.getStringArray(ALERT_KEY)
        if (ids != null && keys != null) ids.zip(keys).forEach { (id, key) -> queue += Pending(id, key) }
        else enqueue(intent)
        val ledger = Ledger.of(this)
        setContent {
            LedgerTheme {
                var loaded by remember { mutableStateOf(false) }
                val snapshot by ledger.snapshot.collectAsState()
                LaunchedEffect(ledger) {
                    withContext(Dispatchers.IO) { ledger.ensureLoaded() }
                    loaded = true
                }
                val pending = queue.firstOrNull()
                val entry = if (loaded && pending != null) {
                    remember(snapshot, pending) { ledger.findPayment(pending.id, pending.key) }
                } else null
                if (loaded && entry == null) LaunchedEffect(pending) { next(pending) }
                if (pending != null && entry != null) key(pending.key) {
                    PaymentCard(entry, pending.key, snapshot, waiting = queue.size - 1, onLater = { next(pending) }) { category, note, account ->
                        withContext(Dispatchers.IO) { ledger.completePayment(pending.id, pending.key, category, note, account) }
                        next(pending)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        enqueue(intent)
        if (visible) queue.forEach { PaymentPrompt.dismiss(this, it.key) }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        queue.forEach { PaymentPrompt.dismiss(this, it.key) }
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray(ENTRY_ID, queue.map { it.id }.toLongArray())
        outState.putStringArray(ALERT_KEY, queue.map { it.key }.toTypedArray())
    }

    private fun enqueue(intent: Intent) {
        val item = Pending(intent.getLongExtra(ENTRY_ID, 0), intent.getStringExtra(ALERT_KEY) ?: return)
        if (item !in queue) queue += item
    }

    private fun next(done: Pending?) {
        queue.remove(done)
        if (queue.isEmpty()) finish()
    }

    companion object {
        const val ENTRY_ID = "entry"
        const val ALERT_KEY = "alert"
    }
}

private val paidAt = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

@Composable
private fun PaymentCard(
    entry: Transaction, alertKey: String, snapshot: LedgerSnapshot, waiting: Int,
    onLater: () -> Unit, onSave: suspend (Category, String, Long?) -> Unit,
) {
    val details = entry.details
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val ranking = remember(entry.id) { rankCategories(details, snapshot.transactions, snapshot.options, entry.id) }
    val initial = details.category.takeIf { it.name.isNotBlank() } ?: ranking.best ?: Category()
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var subcategory by rememberSaveable { mutableStateOf(initial.subcategory) }
    var note by rememberSaveable { mutableStateOf(details.note) }
    var account by rememberSaveable { mutableStateOf(details.accountId) }
    var error by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // The card can appear under a finger that was tapping another app.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(500); ready = true }

    val canSave = ready && !saving && name.isNotBlank()
    fun save() {
        if (!canSave) return
        saving = true
        scope.launch {
            try {
                onSave(Category(name, subcategory), note, account)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                saving = false
            }
        }
    }

    BackHandler(onBack = onLater)
    Box(
        Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null, enabled = ready, onClick = onLater)
            .statusBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = colors.surface,
        ) {
            Column(Modifier.navigationBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (details.direction == Direction.INCOME) "Received" else "Paid",
                            style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                        if (waiting > 0) Text("$waiting more waiting", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    }
                    Column {
                        Text(signedAmount(details), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                        Text(details.party.ifBlank { "Unknown payee" }, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val suffix = entry.alerts.firstOrNull { it.key == alertKey }?.suffix
                        val accountName = snapshot.accounts.firstOrNull { it.id == details.accountId }?.name
                        Text(listOfNotNull(paidAt.format(Instant.ofEpochMilli(details.time).atZone(ZoneId.systemDefault())),
                            accountName, suffix?.let { "••$it" }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (details.accountId == null && snapshot.accounts.any { !it.archived }) {
                        AccountPicker("Account (remembered for next time)", snapshot.accounts, account, { account = it })
                    }
                    CategoryPicker(ranking, Category(name, subcategory)) { name = it.name; subcategory = it.subcategory }
                    OutlinedTextField(
                        note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Note") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                    )
                    if (error) Text("Couldn’t save. Try again.", color = colors.error)
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    TextButton(onClick = onLater, enabled = ready) { Text("Later") }
                    Button(onClick = ::save, enabled = canSave, modifier = Modifier.weight(1f)) { Text("Save") }
                }
            }
        }
    }
}
