package dev.m3.tracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import java.security.MessageDigest
import java.util.concurrent.Executors

class KotakSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        val first = messages.firstOrNull() ?: return
        val address = first.originatingAddress ?: return
        val body = messages.joinToString("") { it.messageBody.orEmpty() }
        val payment = KotakParser.parse(address, body) ?: return
        val time = first.timestampMillis.takeIf { it > 0 } ?: System.currentTimeMillis()
        val pending = goAsync()
        worker.execute {
            try {
                val key = payment.reference?.let { "kotak:${payment.direction.name}:$it" }
                    ?: "message:$time:" + MessageDigest.getInstance("SHA-256")
                        .digest(body.toByteArray())
                        .joinToString("") { "%02x".format(it) }
                // The payment is saved first; the popup is only a way to add to it.
                val id = Ledger.of(context).capture(payment, time, key)
                if (id != null) PaymentPrompt.show(context.applicationContext, id, key)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
