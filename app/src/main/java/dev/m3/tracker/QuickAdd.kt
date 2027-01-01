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
        val scanned = intent.getBooleanExtra(SCANNED, false)
        setContent { LedgerTheme { SaveThenSort(ledger, ::finish) { onSaved -> Pay(ledger, link, scanned, onSaved, ::finish) } } }
    }

    override fun onDestroy() {
        if (isFinishing) ScannedCode.forget(this)
        super.onDestroy()
    }

    private fun handOver(data: Uri) {
        for (app in payApps) {
            val pass = Intent(Intent.ACTION_VIEW, data).setPackage(app.appPackage)
            if (callingActivity != null) pass.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            if (runCatching { startActivity(pass) }.isSuccess) return
        }
    }

    companion object {
        /** Set when the link came from a code M³ scanned, not from a page or another app. */
        internal const val SCANNED = "scanned"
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

private enum class PayStep { ASK, PAYING, PAID, UNSURE, FAILED }

/**
 * A [scanned] code is passed on exactly as it was, so its amount is typed in the payment app. M³ asks for it
 * afterwards, and only if no alert from the bank has recorded the payment by then.
 */
@Composable
private fun Pay(ledger: Ledger, link: UpiLink, scanned: Boolean, onSaved: (PendingPayment) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by ledger.snapshot.collectAsState()
    var amount by rememberSaveable { mutableStateOf(link.paise?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()) }
    var step by rememberSaveable { mutableStateOf(PayStep.ASK) }
    var started by rememberSaveable { mutableStateOf(0L) }
    var reference by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val paise = parsePaise(amount)
    val name = link.name.ifBlank { link.payee }
    LaunchedEffect(ledger) { withContext(Dispatchers.IO) { ledger.ensureLoaded() } }

    fun record() {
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
    // The bank's alert has recorded this payment, and its own card asks for the category.
    val heard = scanned && (step == PayStep.PAYING || step == PayStep.UNSURE || step == PayStep.PAID) &&
        snapshot.transactions.any { it.isAlertSince(started, link.paise) }
    LaunchedEffect(heard) { if (heard) onClose() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val answer = UpiOutcome.answer(result.data)
        when (UpiOutcome.of(answer)) {
            UpiOutcome.PAID -> {
                reference = UpiOutcome.reference(answer)
                if (paise != null) record() else step = PayStep.PAID
            }
            UpiOutcome.FAILED -> step = PayStep.FAILED
            UpiOutcome.UNKNOWN -> step = PayStep.UNSURE
        }
    }
    fun pay(app: AlertSource) {
        val asked = paise
        if (asked == null && !scanned) return
        error = null
        reference = null
        started = System.currentTimeMillis()
        step = PayStep.PAYING
        try {
            val plain = Intent(Intent.ACTION_VIEW, if (scanned || asked == null) Uri.parse(link.raw) else link.withAmount(asked))
                .setPackage(app.appPackage)
            val picture = if (scanned && app == AlertSource.GOOGLE_PAY)
                runCatching { ScannedCode.share(context, link.raw, app.appPackage!!) }.getOrNull() else null
            try {
                launcher.launch(picture ?: plain)
            } catch (problem: ActivityNotFoundException) {
                // An older Google Pay may not take pictures.
                if (picture == null) throw problem
                launcher.launch(plain)
            }
        } catch (_: ActivityNotFoundException) {
            step = PayStep.ASK
            error = "${app.appName} can’t open this. Try the other app."
        }
    }

    val title = when (step) {
        PayStep.ASK -> "Pay $name"
        PayStep.PAYING -> "Waiting for the payment"
        PayStep.PAID -> "How much did you pay?"
        PayStep.UNSURE -> "Did it go through?"
        PayStep.FAILED -> "Not paid"
    }
    AskCard(title, onClose) {
        if (step == PayStep.ASK) {
            if (link.name.isNotBlank()) Text(link.payee, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (scanned) Text(
                if (link.paise == null) "You’ll enter the amount in the payment app."
                else "The code asks for ${formatInr(BigDecimal.valueOf(link.paise, 2))}.",
            )
            else AmountField(amount, { amount = it }, { pay(payApps.first()) }, fixed = link.paise != null)
            if (!scanned && !link.amountGoesAlong) Text("This shop’s code needs you to enter the same amount again in the payment app.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Problem(it) }
            MainButton("Pay with ${payApps.first().appName}", scanned || paise != null) { pay(payApps.first()) }
            for (app in payApps.drop(1)) TextButton({ pay(app) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), scanned || paise != null) {
                Text("Use ${app.appName}")
            }
        } else {
            val asked = (if (scanned) link.paise else paise)?.let { formatInr(BigDecimal.valueOf(it, 2)) } ?: "the payment"
            Text(
                when (step) {
                    PayStep.FAILED -> "The payment app says $asked to $name didn’t go through. Nothing was recorded."
                    PayStep.PAID -> "Your payment to $name went through."
                    PayStep.UNSURE -> "The payment app didn’t say whether $asked to $name was paid. Check there before paying again."
                    else -> "$asked to $name".replaceFirstChar(Char::uppercase)
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (scanned && link.paise == null && (step == PayStep.UNSURE || step == PayStep.PAID)) {
                AmountField(amount, { amount = it }, ::record)
            }
            error?.let { Problem(it) }
            when (step) {
                PayStep.FAILED -> MainButton("Close", true, onClose)
                PayStep.PAID -> MainButton("Record it", paise != null, ::record)
                // Without an amount yet, the next step asks for it.
                PayStep.PAYING -> MainButton("Yes, record it", true) { if (paise != null) record() else step = PayStep.PAID }
                else -> MainButton("Yes, record it", paise != null, ::record)
            }
            TextButton(
                {
                    if (step != PayStep.FAILED) onClose()
                    else if (paise != null) record() else step = PayStep.PAID
                },
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(when (step) {
                    PayStep.FAILED -> "It did go through, record it"
                    PayStep.PAID -> "Don’t record it"
                    else -> "No, it wasn’t paid"
                })
            }
        }
    }
}

/** Whether the bank or a payment app reported this expense after [started]. */
internal fun Transaction.isAlertSince(started: Long, paise: Long?): Boolean =
    details.direction == Direction.EXPENSE && alerts.any {
        AlertSource.ofKey(it.key) !in setOf(AlertSource.HAND, AlertSource.M3_PAY) && it.direction == Direction.EXPENSE &&
            it.time >= started && (paise == null || it.paise == paise)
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
