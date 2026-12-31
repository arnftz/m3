package dev.m3.tracker

import android.content.Intent
import android.net.Uri
import org.json.JSONObject

/** What a UPI QR code or link asks for. The original text is kept, because shops can sign it. */
internal data class UpiLink(val raw: String, val payee: String, val name: String, val paise: Long?, val signed: Boolean) {
    /** The shop fixed the amount, or signed a link that cannot be added to. */
    val amountGoesAlong: Boolean get() = paise != null || !signed

    fun withAmount(amount: Long): Uri {
        if (!amountGoesAlong || paise != null) return Uri.parse(raw)
        val present = Uri.parse(raw).queryParameterNames.map { it.lowercase() }
        // An empty or zero amount would win over the one added at the end.
        val clean = raw.substringBefore('#').replace(Regex("""(?<=[?&])am=[^&]*(?:&|$)""", RegexOption.IGNORE_CASE), "").trimEnd('&')
        return Uri.parse(clean + "&am=${amount / 100}.${"%02d".format(amount % 100)}" + if ("cu" in present) "" else "&cu=INR")
    }

    companion object {
        private val address = Regex("""[A-Za-z0-9._\-]{2,}@[A-Za-z0-9.\-]{2,}""")

        fun parse(text: String): UpiLink? = runCatching {
            val uri = Uri.parse(text.trim())
            if (!uri.scheme.equals("upi", ignoreCase = true) || !uri.host.equals("pay", ignoreCase = true)) return null
            fun value(name: String) = uri.queryParameterNames.firstOrNull { it.equals(name, ignoreCase = true) }
                ?.let(uri::getQueryParameter)?.trim().orEmpty()
            val payee = value("pa")
            if (!address.matches(payee) || value("cu").let { it.isNotEmpty() && !it.equals("INR", ignoreCase = true) }) return null
            val amount = value("am")
            val paise = parsePaise(amount)
            // An amount that makes no sense is not something to guess about.
            if (paise == null && amount.isNotEmpty() && amount.toBigDecimalOrNull()?.signum() != 0) return null
            UpiLink(text.trim(), payee, value("pn").replace('+', ' ').take(80), paise, value("sign").isNotEmpty())
        }.getOrNull()
    }
}

/** What the payment app said when it closed. Apps are known to say nothing after a payment that worked. */
internal enum class UpiOutcome {
    PAID, FAILED, UNKNOWN;

    companion object {
        fun of(answer: Map<String, String>): UpiOutcome = when (answer["status"]?.lowercase()) {
            "success" -> PAID
            "failure", "failed" -> FAILED
            else -> UNKNOWN
        }

        /** The answer is a query string in one extra, JSON in another, or one extra per value, depending on the app. */
        fun answer(data: Intent?): Map<String, String> {
            val extras = data?.extras ?: return emptyMap()
            val found = HashMap<String, String>()
            @Suppress("DEPRECATION")
            for (key in extras.keySet()) (extras.get(key) as? String)?.let { found[key.lowercase()] = it }
            found["response"]?.split('&')?.forEach { part ->
                if ('=' in part) found.putIfAbsent(part.substringBefore('=').lowercase(), part.substringAfter('='))
            }
            found["tezresponse"]?.let { text ->
                runCatching { JSONObject(text) }.getOrNull()?.let { json ->
                    for (key in json.keys()) found.putIfAbsent(key.lowercase(), json.optString(key))
                }
            }
            return found
        }

        /** The bank's 12-digit number, which the SMS repeats. */
        fun reference(answer: Map<String, String>): String? =
            listOf("approvalrefno", "txnid").firstNotNullOfOrNull { key ->
                answer[key]?.takeIf { Regex("""\d{12}""").matches(it) }
            }
    }
}
