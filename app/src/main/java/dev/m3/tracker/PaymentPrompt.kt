package dev.m3.tracker

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Asks for the details of a payment that has already been saved. */
internal object PaymentPrompt {
    private const val CHANNEL = "payments"
    private const val NOTIFICATION_ID = 1

    fun canPopUp(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun canNotify(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    fun show(context: Context, id: Long, key: String) {
        val entry = Ledger.of(context).findPayment(id, key) ?: return
        val intent = Intent(context, PaymentPopupActivity::class.java)
            .setData(Uri.fromParts("m3-payment", key, null))
            .putExtra(PaymentPopupActivity.ENTRY_ID, id)
            .putExtra(PaymentPopupActivity.ALERT_KEY, key)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val popUp = canPopUp(context)
        // The notification stays until the popup is actually on screen, in case the phone blocks or delays it.
        if (canNotify(context)) runCatching { notify(context, entry, key, intent, quiet = popUp) }
        if (popUp) runCatching { context.startActivity(intent) }
    }

    fun dismiss(context: Context, key: String) = NotificationManagerCompat.from(context).cancel(key, NOTIFICATION_ID)

    @SuppressLint("MissingPermission")
    private fun notify(context: Context, entry: Transaction, key: String, intent: Intent, quiet: Boolean) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "New payments", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Add a category and note to a payment M³ just saved"
            },
        )
        fun builder() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_payment)
        val details = entry.details
        val party = details.party.ifBlank { "Unknown payee" }
        manager.notify(key, NOTIFICATION_ID, builder()
            .setContentTitle("${signedAmount(details)} · $party")
            .setContentText(details.category.label.ifBlank { "Tap to choose a category" })
            .setContentIntent(PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().setContentTitle("New payment saved").build())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(quiet)
            .setAutoCancel(true)
            .build())
    }
}
