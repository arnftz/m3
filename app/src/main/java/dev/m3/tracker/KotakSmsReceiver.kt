package dev.m3.tracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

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
        PaymentInbox.worker.execute {
            try {
                val key = payment.reference?.let { "kotak:${payment.direction.name}:$it" }
                    ?: "message:$time:${PaymentInbox.digest(body)}"
                PaymentInbox.record(context, payment, time, key)
            } finally {
                pending.finish()
            }
        }
    }
}
