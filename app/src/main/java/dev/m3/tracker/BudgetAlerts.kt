package dev.m3.tracker

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.YearMonth

internal const val ACTION_OPEN_BUDGETS = "dev.m3.tracker.OPEN_BUDGETS"

internal data class BudgetAlert(val key: String, val status: BudgetStatus)

/** What to show, what to take down, and what has now been said. */
internal data class BudgetNews(val notify: List<BudgetAlert>, val cancel: Set<String>, val told: Set<String>)

internal fun budgetKey(month: YearMonth, level: BudgetLevel, category: String): String = "$month|${level.name}|$category"

/**
 * Each level is said once a month, even if spending drops back and rises again. Going straight over says only that.
 * The [changed] budget, which the owner has just saved or removed, starts afresh: what already holds for it counts as
 * said. Null when none was changed. A blank name is all spending.
 */
internal fun budgetAlerts(
    statuses: List<BudgetStatus>, month: YearMonth, told: Set<String>, changed: String? = null,
): BudgetNews {
    val notify = mutableListOf<BudgetAlert>()
    val holding = mutableSetOf<String>()
    for (status in statuses) {
        if (status.level == BudgetLevel.NONE) continue
        holding += budgetKey(month, BudgetLevel.NEAR, status.category)
        if (status.level == BudgetLevel.OVER) holding += budgetKey(month, BudgetLevel.OVER, status.category)
        val key = budgetKey(month, status.level, status.category)
        if (status.category != changed && key !in told) notify += BudgetAlert(key, status)
    }
    val cancel = told.filter { it.startsWith("$month|") && it !in holding }.toSet()
    val afresh = changed?.let { name -> BudgetLevel.entries.map { budgetKey(month, it, name) }.toSet() }.orEmpty()
    val said = told.filter { it.startsWith("$month|") && it !in afresh }
    return BudgetNews(notify, cancel, holding + said)
}

/** One notification when a limit is close and one when it is passed. */
internal object BudgetAlerts {
    private const val CHANNEL = "budgets"
    private const val NOTIFICATION_ID = 2
    private const val SETTLE_MILLIS = 8_000L
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val pending = Any()

    /** Waits a little first, so a category that is undone at once raises nothing. */
    fun check(context: Context) {
        val app = context.applicationContext
        handler.removeCallbacksAndMessages(pending)
        handler.postAtTime(
            { PaymentInbox.worker.execute { runCatching { run(app, changed = null) } } },
            pending, SystemClock.uptimeMillis() + SETTLE_MILLIS,
        )
    }

    /** Call right after the owner saves or removes a budget: they have just seen where that one stands. */
    fun saved(context: Context, changed: String) {
        runCatching { run(context.applicationContext, changed) }
    }

    @Synchronized
    private fun run(context: Context, changed: String?) {
        val ledger = Ledger.of(context)
        ledger.ensureLoaded()
        val month = YearMonth.now()
        val preferences = context.getSharedPreferences("budget_alerts", Context.MODE_PRIVATE)
        val news = budgetAlerts(budgetStatuses(ledger.snapshot.value, month), month,
            preferences.getStringSet("told", null).orEmpty(), changed)
        val manager = NotificationManagerCompat.from(context)
        news.cancel.forEach { manager.cancel(it, NOTIFICATION_ID) }
        var told = news.told
        for (alert in news.notify) {
            val category = alert.status.category
            // The newer message replaces the "close" one.
            if (alert.status.level == BudgetLevel.OVER) {
                manager.cancel(budgetKey(month, BudgetLevel.NEAR, category), NOTIFICATION_ID)
            }
            // What could not be shown is tried again after the next change.
            if (!PaymentPrompt.canNotify(context) || runCatching { notify(context, alert) }.isFailure) told = told - alert.key
        }
        preferences.edit().putStringSet("told", told).apply()
    }

    @SuppressLint("MissingPermission")
    private fun notify(context: Context, alert: BudgetAlert) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Budgets", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When spending is close to or over a monthly budget"
            },
        )
        fun builder() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_payment)
        val status = alert.status
        // The action keeps this PendingIntent apart from the bill reminders', which also open MainActivity.
        val open = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_BUDGETS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        manager.notify(alert.key, NOTIFICATION_ID, builder()
            .setContentTitle(status.label + if (status.level == BudgetLevel.OVER) " is over budget" else " is close to its budget")
            .setContentText(budgetText(status))
            .setContentIntent(PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().setContentTitle("Budget update").build())
            .setAutoCancel(true)
            .build())
    }
}
