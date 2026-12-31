package dev.m3.tracker

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.util.UUID

private val shape = RoundedCornerShape(12.dp)

/** Asks for an amount, saves it, then shows the usual payment card. Opened from the home screen widget. */
class QuickAddActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val ledger = Ledger.of(this)
        setContent { LedgerTheme { SaveThenSort(ledger, ::finish) { onSaved -> QuickAdd(ledger, onSaved, ::finish) } } }
    }
}

/**
 * Starts a payment in Google Pay or Kotak811 from a scanned UPI link, and records it once it went through.
 * M³ never sees the PIN and cannot pay by itself: the payment app always asks.
 */
class PayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.dataString?.let(UpiLink::parse)
        // Another app wants the answer to its own checkout, so step aside. The bank's alert still records it.
        if (callingActivity != null || link == null) {
            if (savedInstanceState == null) intent.data?.let(::handOver)
            finish()
            return
        }
        enableEdgeToEdge()
        val ledger = Ledger.of(this)
        setContent { LedgerTheme { SaveThenSort(ledger, ::finish) { onSaved -> Pay(ledger, link, onSaved, ::finish) } } }
    }

    private fun handOver(data: Uri) {
        for (app in payApps) {
            val pass = Intent(Intent.ACTION_VIEW, data).setPackage(app.appPackage)
            if (callingActivity != null) pass.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            if (runCatching { startActivity(pass) }.isSuccess) return
        }
    }
}

internal val payApps = listOf(AlertSource.GOOGLE_PAY, AlertSource.KOTAK811)

@Composable
private fun SaveThenSort(ledger: Ledger, onClose: () -> Unit, ask: @Composable (onSaved: (PendingPayment) -> Unit) -> Unit) {
    var id by rememberSaveable { mutableStateOf<Long?>(null) }
    var key by rememberSaveable { mutableStateOf("") }
    val saved = id
    if (saved == null) ask { id = it.id; key = it.key }
    else PaymentQueue(remember { mutableStateListOf(PendingPayment(saved, key)) }, ledger, onEmpty = onClose)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickAdd(ledger: Ledger, onSaved: (PendingPayment) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("quick-add", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val snapshot by ledger.snapshot.collectAsState()
    var amount by rememberSaveable { mutableStateOf("") }
    var received by rememberSaveable { mutableStateOf(false) }
    // An account id, or 0 for cash that has no account yet.
    var account by rememberSaveable { mutableStateOf<Long?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ledger) { withContext(Dispatchers.IO) { ledger.ensureLoaded() } }

    val usable = snapshot.accounts.filter { !it.archived && it.type != AccountType.DEBT && it.type != AccountType.SAVINGS }
    val hasCash = usable.any { it.type == AccountType.CASH }
    val chosen = account ?: settings.getLong("account", -1).takeIf { last -> usable.any { it.id == last } }
        ?: usable.firstOrNull { it.type == AccountType.BANK }?.id ?: usable.firstOrNull()?.id
    val paise = parsePaise(amount)

    fun save() {
        if (saving || paise == null) return
        saving = true
        error = null
        scope.launch {
            val key = "${AlertSource.HAND.prefix}${UUID.randomUUID()}"
            val payment = KotakPayment(paise, if (received) Direction.INCOME else Direction.EXPENSE, "", null, null)
            val id = runCatching {
                withContext(Dispatchers.IO) {
                    val own = if (chosen == 0L) ledger.cashAccount() else chosen
                    if (own != null) settings.edit().putLong("account", own).apply()
                    ledger.capture(payment, System.currentTimeMillis(), key, own)
                }
            }.getOrNull()
            saving = false
            if (id != null) onSaved(PendingPayment(id, key)) else error = "Couldn’t save. Try again."
        }
    }

    AskCard(if (received) "Money in" else "Quick add", onClose) {
        AmountField(amount, { amount = it }, ::save)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Chip("Spent", !received, enabled = true) { received = false }
            Chip("Received", received, enabled = true) { received = true }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (own in usable) Chip(own.name, own.id == chosen, enabled = true) { account = own.id }
            if (!hasCash) Chip("Cash", chosen == 0L, enabled = true) { account = 0L }
        }
        error?.let { Problem(it) }
        MainButton("Next", paise != null && !saving, ::save)
    }
}

private enum class PayStep { ASK, PAYING, UNSURE, FAILED }

@Composable
private fun Pay(ledger: Ledger, link: UpiLink, onSaved: (PendingPayment) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var amount by rememberSaveable { mutableStateOf(link.paise?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()) }
    var step by rememberSaveable { mutableStateOf(PayStep.ASK) }
    var started by rememberSaveable { mutableStateOf(0L) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val paise = parsePaise(amount)
    val name = link.name.ifBlank { link.payee }
    LaunchedEffect(ledger) { withContext(Dispatchers.IO) { ledger.ensureLoaded() } }

    fun record(reference: String?) {
        val paid = paise ?: return
        scope.launch {
            val key = "${AlertSource.M3_PAY.prefix}$started"
            val payment = KotakPayment(paid, Direction.EXPENSE, name, reference, null)
            runCatching { withContext(Dispatchers.IO) { ledger.capture(payment, started, key) } }
                // Null means the bank's alert got here first, and its own card asks for the category.
                .onSuccess { id -> if (id != null) onSaved(PendingPayment(id, key)) else onClose() }
                .onFailure { step = PayStep.UNSURE; error = "Couldn’t save. Try again." }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val answer = UpiOutcome.answer(result.data)
        when (UpiOutcome.of(answer)) {
            UpiOutcome.PAID -> record(UpiOutcome.reference(answer))
            UpiOutcome.FAILED -> step = PayStep.FAILED
            UpiOutcome.UNKNOWN -> step = PayStep.UNSURE
        }
    }
    fun pay(app: AlertSource) {
        val asked = paise ?: return
        error = null
        started = System.currentTimeMillis()
        step = PayStep.PAYING
        try {
            launcher.launch(Intent(Intent.ACTION_VIEW, link.withAmount(asked)).setPackage(app.appPackage))
        } catch (_: ActivityNotFoundException) {
            step = PayStep.ASK
            error = "${app.appName} can’t open this. Try the other app."
        }
    }

    val title = when (step) {
        PayStep.ASK -> "Pay $name"
        PayStep.PAYING -> "Waiting for the payment"
        PayStep.UNSURE -> "Did it go through?"
        PayStep.FAILED -> "Not paid"
    }
    AskCard(title, onClose) {
        if (step == PayStep.ASK) {
            if (link.name.isNotBlank()) Text(link.payee, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AmountField(amount, { amount = it }, { pay(payApps.first()) }, fixed = link.paise != null)
            if (!link.amountGoesAlong) Text("This shop’s code needs you to enter the same amount again in the payment app.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Problem(it) }
            MainButton("Pay with ${payApps.first().appName}", paise != null) { pay(payApps.first()) }
            for (app in payApps.drop(1)) TextButton({ pay(app) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), paise != null) {
                Text("Use ${app.appName}")
            }
        } else {
            val asked = paise?.let { formatInr(BigDecimal.valueOf(it, 2)) }.orEmpty()
            Text(
                when (step) {
                    PayStep.FAILED -> "The payment app says $asked to $name didn’t go through. Nothing was recorded."
                    PayStep.UNSURE -> "The payment app didn’t say whether $asked to $name was paid. Check there before paying again."
                    else -> "$asked to $name"
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            error?.let { Problem(it) }
            if (step == PayStep.FAILED) MainButton("Close", true, onClose)
            else MainButton("Yes, record it", true) { record(null) }
            TextButton({ if (step == PayStep.FAILED) record(null) else onClose() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (step == PayStep.FAILED) "It did go through, record it" else "No, it wasn’t paid")
            }
        }
    }
}

@Composable
private fun AskCard(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    BackHandler(onBack = onClose)
    Box(
        Modifier.fillMaxSize().clickable(source, indication = null, onClickLabel = "Close", onClick = onClose).statusBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Surface(onClose, Modifier.size(48.dp), shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Box(contentAlignment = Alignment.Center) { Icon(LedgerIcons.Close, "Close") }
                    }
                }
                content()
            }
        }
    }
}

@Composable
private fun AmountField(value: String, onChange: (String) -> Unit, onDone: () -> Unit, fixed: Boolean = false) {
    val focus = remember { FocusRequester() }
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    TextField(
        value,
        { text -> if (text.length <= 10 && Regex("""\d*(?:\.\d{0,2})?""").matches(text)) onChange(text) },
        Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Amount in rupees" },
        readOnly = fixed, singleLine = true, shape = shape, textStyle = MaterialTheme.typography.displaySmall,
        prefix = { Text("₹", style = MaterialTheme.typography.displaySmall) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { onDone() }),
        colors = TextFieldDefaults.colors(focusedContainerColor = container, unfocusedContainerColor = container,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
    )
    if (!fixed) LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun Problem(message: String) =
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)

@Composable
private fun MainButton(label: String, enabled: Boolean, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = shape,
    colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.ledger.accent, contentColor = MaterialTheme.ledger.onAccent,
    ),
) { Text(label) }
