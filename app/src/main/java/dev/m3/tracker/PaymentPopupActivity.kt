package dev.m3.tracker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PendingPayment(val id: Long, val key: String)

/** Opens the payment card from a notification or the review button. The payment is already saved, so leaving it loses nothing. */
class PaymentPopupActivity : ComponentActivity() {
    private val queue = mutableStateListOf<PendingPayment>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val ids = savedInstanceState?.getLongArray(ENTRY_ID)
        val keys = savedInstanceState?.getStringArray(ALERT_KEY)
        if (ids != null && keys != null) ids.zip(keys).forEach { (id, key) -> queue += PendingPayment(id, key) }
        else enqueue(intent)
        val ledger = Ledger.of(this)
        val review = intent.getBooleanExtra(REVIEW, false)
        setContent { LedgerTheme { PaymentQueue(queue, ledger, onlyUnfinished = review, onEmpty = ::finish) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        enqueue(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray(ENTRY_ID, queue.map { it.id }.toLongArray())
        outState.putStringArray(ALERT_KEY, queue.map { it.key }.toTypedArray())
    }

    private fun enqueue(intent: Intent) {
        val ids = intent.getLongArrayExtra(ENTRY_ID) ?: return
        val keys = intent.getStringArrayExtra(ALERT_KEY) ?: return
        for ((id, key) in ids.zip(keys)) {
            val item = PendingPayment(id, key)
            PaymentOverlay.remove(item)
            PaymentPrompt.dismiss(this, key)
            if (item !in queue) queue += item
        }
    }

    companion object {
        const val ENTRY_ID = "entry"
        const val ALERT_KEY = "alert"
        private const val REVIEW = "review"

        internal fun intent(context: Context, payments: List<PendingPayment>, review: Boolean = false): Intent =
            Intent(context, PaymentPopupActivity::class.java)
                .putExtra(ENTRY_ID, payments.map { it.id }.toLongArray())
                .putExtra(ALERT_KEY, payments.map { it.key }.toTypedArray())
                .putExtra(REVIEW, review)
    }
}

/** Shows waiting payments one at a time, skipping any that were deleted or changed elsewhere. */
@Composable
internal fun PaymentQueue(
    queue: SnapshotStateList<PendingPayment>, ledger: Ledger, onlyUnfinished: Boolean = false, onEmpty: () -> Unit,
) {
    var loaded by remember { mutableStateOf(false) }
    val snapshot by ledger.snapshot.collectAsState()
    LaunchedEffect(ledger) {
        withContext(Dispatchers.IO) { ledger.ensureLoaded() }
        loaded = true
    }
    fun next(done: PendingPayment?) {
        queue.remove(done)
        if (queue.isEmpty()) onEmpty()
    }
    val pending = queue.firstOrNull()
    if (!loaded) return
    if (pending == null) {
        LaunchedEffect(Unit) { next(null) }
        return
    }
    key(pending.key) {
        // Once shown, the card stays through its own save, which can turn the entry into a transfer.
        var shown by rememberSaveable { mutableStateOf(false) }
        val entry = snapshot.transactions.firstOrNull { entry ->
            entry.id == pending.id && entry.alerts.any { it.key == pending.key }
        }
        val show = entry != null && (shown || ledger.findPayment(pending.id, pending.key) != null &&
            (!onlyUnfinished || entry.needsReview))
        if (show) {
            SideEffect { shown = true }
            PaymentCard(ledger, checkNotNull(entry), pending.key, snapshot, waiting = queue.size - 1) { next(pending) }
        } else LaunchedEffect(Unit) { next(pending) }
    }
}
