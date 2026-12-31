package dev.m3.tracker

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

private val remindAt = LocalTime.of(9, 0)

private fun reminderKey(due: Due) = "${due.date}|${due.rule.party}"

/** Unpaid payments due today or tomorrow that have not had their one notification. */
internal fun toNotify(rules: List<RecurringRule>, transactions: List<Transaction>, today: LocalDate, sent: Set<String>): List<Due> =
    comingUp(rules, transactions, today).filter {
        (it.date == today || it.date == today.plusDays(1)) && reminderKey(it) !in sent
    }

/** The keys to remember after notifying [notified]; ones for past dates can never be asked about again. */
internal fun remindersSent(sent: Set<String>, notified: List<Due>, today: LocalDate): Set<String> =
    (sent + notified.map(::reminderKey)).filterTo(mutableSetOf()) { it.substringBefore('|') >= today.toString() }

internal fun nextReminder(now: LocalDateTime): LocalDateTime {
    val today = now.toLocalDate().atTime(remindAt)
    return if (now < today) today else today.plusDays(1)
}

/** Says the day before that a repeating payment is due. It never pays or records anything. */
class RecurringReminder : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val alarm = intent.action == REMIND
        // A phone that was off at nine still gets today's reminder when it starts.
        val missed = intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        val pending = goAsync()
        PaymentInbox.worker.execute {
            try {
                runCatching {
                    Ledger.of(app).ensureLoaded()
                    if (alarm || (missed && LocalTime.now() >= remindAt)) notifyDue(app)
                    // Having just checked, the next time is always a later nine o'clock.
                    schedule(app, catchUp = !alarm && !missed)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val REMIND = "dev.m3.tracker.REMIND"
        private const val CHANNEL = "reminders"
        private const val NOTIFICATION_ID = 2
        private const val PREFERENCES = "recurring"
        private const val SENT = "sent"
        private const val WINDOW_MILLIS = 60 * 60 * 1000L

        private fun sent(context: Context): Set<String> =
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getStringSet(SENT, null).orEmpty()

        /**
         * Sets or clears the alarm; call off the main thread. After nine, something still unannounced is sent at
         * once, because moving the alarm to tomorrow would drop one that had not fired yet.
         */
        internal fun schedule(context: Context, catchUp: Boolean = true) {
            val ledger = Ledger.of(context)
            ledger.ensureLoaded()
            val snapshot = ledger.snapshot.value
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = PendingIntent.getBroadcast(context, 0,
                Intent(context, RecurringReminder::class.java).setAction(REMIND),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (snapshot.recurring.none { it.active }) {
                alarms.cancel(intent)
                return
            }
            val now = LocalDateTime.now()
            val overdue = catchUp && now.toLocalTime() >= remindAt && PaymentPrompt.canNotify(context) &&
                toNotify(snapshot.recurring, snapshot.transactions, now.toLocalDate(), sent(context)).isNotEmpty()
            val time = if (overdue) now else nextReminder(now)
            alarms.setWindow(AlarmManager.RTC_WAKEUP, time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                WINDOW_MILLIS, intent)
        }

        @SuppressLint("MissingPermission")
        private fun notifyDue(context: Context) {
            if (!PaymentPrompt.canNotify(context)) return
            val snapshot = Ledger.of(context).snapshot.value
            val today = LocalDate.now()
            val sent = sent(context)
            val due = toNotify(snapshot.recurring, snapshot.transactions, today, sent)
            if (due.isEmpty()) return
            val manager = NotificationManagerCompat.from(context)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "A repeating payment is due"
                },
            )
            fun builder() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_payment)
            val open = PendingIntent.getActivity(context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE)
            for (item in due) manager.notify(reminderKey(item), NOTIFICATION_ID, builder()
                .setContentTitle(item.rule.title)
                .setContentText("${inr(item.rule.paise)}, ${dueLabel(item.date, today).replaceFirstChar(Char::lowercase)}")
                .setContentIntent(open)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(builder().setContentTitle("A payment is due soon").build())
                .setAutoCancel(true)
                .build())
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putStringSet(SENT, remindersSent(sent, due, today)).apply()
        }
    }
}
