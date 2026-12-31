package dev.m3.tracker

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Saves payments one at a time, whichever way M³ heard about them, and asks about each new one once. */
internal object PaymentInbox {
    val worker: ExecutorService = Executors.newSingleThreadExecutor()

    fun record(context: Context, payment: KotakPayment, time: Long, key: String) {
        // The payment is saved first; the popup is only a way to add to it.
        val id = Ledger.of(context).capture(payment, time, key)
        if (id != null) PaymentPrompt.show(context.applicationContext, id, key)
    }

    fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/**
 * Hears about payments from the Google Pay and Kotak811 notifications, often before the bank's SMS.
 * Android hands over notifications from every app; anything from another app is dropped before its text is read.
 */
class PaymentAlertListener : NotificationListenerService() {
    /** Catches up on alerts that arrived while Android had this service stopped. */
    override fun onListenerConnected() {
        val since = System.currentTimeMillis() - CATCH_UP_MILLIS
        runCatching { activeNotifications }.getOrNull().orEmpty().filter { it.postTime >= since }.sortedBy { it.postTime }
            .forEach(::read)
    }

    override fun onNotificationPosted(notification: StatusBarNotification) = read(notification)

    private fun read(alert: StatusBarNotification) {
        val source = AlertSource.ofPackage(alert.packageName) ?: return
        val skipped = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT
        if (alert.notification.flags and skipped != 0) return
        val extras = alert.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val time = alert.postTime
        val slot = alert.key
        val context = applicationContext
        PaymentInbox.worker.execute {
            // A failure here must not take the app down; the bank's SMS still records the payment.
            runCatching {
                val payment = AppAlertParser.parse(title, body)
                if (payment != null) PaymentInbox.record(context, payment, time, key(source, payment, slot, title + "\n" + body, time))
                else if (AppAlertParser.mentionsMoney(title, body)) UnreadAlerts.add(context, UnreadAlert(source, title, body, time))
            }.onFailure { Log.w("M3", "Couldn’t save a payment notification: ${it.javaClass.simpleName}") }
        }
    }

    companion object {
        private const val CATCH_UP_MILLIS = 12 * 60 * 60 * 1000L

        internal fun key(source: AlertSource, payment: KotakPayment, slot: String, text: String, time: Long): String =
            payment.reference?.let { "${source.prefix}ref:${payment.direction.name}:$it" }
                ?: "${source.prefix}id:${PaymentInbox.digest(slot + "\n" + text)}:$time"

        internal fun isOn(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        /** Android can leave the service stopped after an app update until something asks for it. */
        internal fun wake(context: Context) {
            if (isOn(context)) runCatching { requestRebind(ComponentName(context, PaymentAlertListener::class.java)) }
        }

        internal fun openSettings(context: Context) {
            val own = ComponentName(context, PaymentAlertListener::class.java)
            val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            val page = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) list
            else Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, own.flattenToString())
            runCatching { context.startActivity(page) }.onFailure { runCatching { context.startActivity(list) } }
        }
    }
}

internal data class UnreadAlert(val source: AlertSource, val title: String, val body: String, val time: Long)

/** The last few Google Pay and Kotak811 notifications that name an amount but could not be read. Never backed up. */
internal object UnreadAlerts {
    private const val KEEP = 20

    private fun file(context: Context) = File(context.noBackupFilesDir, "unread-alerts.json")

    @Synchronized
    fun all(context: Context): List<UnreadAlert> = runCatching {
        val json = JSONArray(file(context).readText())
        List(json.length()) { index ->
            val item = json.getJSONObject(index)
            UnreadAlert(AlertSource.valueOf(item.getString("source")), item.getString("title"), item.getString("body"),
                item.getLong("time"))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun add(context: Context, alert: UnreadAlert) {
        val others = all(context).filterNot { it.source == alert.source && it.title == alert.title && it.body == alert.body }
        val json = JSONArray()
        for (item in (listOf(alert) + others).take(KEEP)) json.put(JSONObject().put("source", item.source.name)
            .put("title", item.title).put("body", item.body).put("time", item.time))
        file(context).writeText(json.toString())
    }

    @Synchronized
    fun clear(context: Context) {
        file(context).delete()
    }
}
