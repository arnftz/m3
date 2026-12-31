package dev.m3.tracker

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** History prepared outside the app, such as from a Realbyte export. */
internal class LedgerImport(val accounts: List<ImportAccount>, val entries: List<ImportEntry>) {
    companion object {
        fun parse(text: String): LedgerImport {
            val root = runCatching { JSONObject(text) }.getOrNull()
            require(root != null && root.optString("format") == "m3-import" && root.optInt("version") == 1) {
                "This isn’t an M³ import file."
            }
            return runCatching {
                LedgerImport(root.getJSONArray("accounts").map(::account), root.getJSONArray("entries").map(::entry))
            }.getOrElse { throw IllegalArgumentException("The import file is damaged.", it) }
        }

        private fun account(json: JSONObject) = ImportAccount(
            json.getString("name"), AccountType.valueOf(json.getString("type")),
            if (json.has("openingPaise")) json.getLong("openingPaise") else null,
            json.text("openingDate")?.let(LocalDate::parse), json.text("kotakSuffix"),
        )

        private fun entry(json: JSONObject): ImportEntry {
            val time = json.getLong("time")
            val tags = json.optJSONArray("tags") ?: JSONArray()
            return ImportEntry(
                json.getString("key"),
                EntryDetails(
                    json.getLong("paise"), Direction.valueOf(json.getString("direction")), json.optString("party"),
                    Category(json.optString("category"), json.optString("subcategory")), time,
                    tags = List(tags.length(), tags::getString), note = json.optString("note"),
                ),
                json.text("account"), json.text("destination"),
                json.text("reference")?.let {
                    val direction = Direction.valueOf(json.getString("alertDirection"))
                    SmsSource("kotak:${direction.name}:$it", it, json.text("suffix"), direction, time)
                },
            )
        }

        private fun JSONObject.text(name: String): String? = if (has(name)) getString(name) else null
        private fun <T> JSONArray.map(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }
    }
}

internal class ImportAccount(
    val name: String, val type: AccountType, val openingPaise: Long?, val openingDate: LocalDate?, val kotakSuffix: String?,
)

internal class ImportEntry(
    val key: String, val details: EntryDetails, val account: String?, val destination: String?, val alert: SmsSource?,
)
