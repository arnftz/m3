package dev.m3.tracker

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.contentValuesOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.time.LocalDate

internal class Ledger private constructor(context: Context, name: String = "ledger.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 2) {

    private val mutableSnapshot = MutableStateFlow(LedgerSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE entries (
                id INTEGER PRIMARY KEY, paise INTEGER NOT NULL, direction TEXT NOT NULL,
                party TEXT NOT NULL, category TEXT NOT NULL, time INTEGER NOT NULL, sms_key TEXT UNIQUE
            )""",
        )
        db.execSQL(
            """CREATE TABLE categories (
                party TEXT NOT NULL, direction TEXT NOT NULL, category TEXT NOT NULL,
                PRIMARY KEY (party, direction)
            )""",
        )
        upgradeToDetails(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 1) upgradeToDetails(db)
    }

    private fun upgradeToDetails(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE accounts (
                id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, type TEXT NOT NULL,
                opening_paise INTEGER, opening_date TEXT, archived INTEGER NOT NULL DEFAULT 0
            )""",
        )
        db.execSQL("ALTER TABLE entries ADD COLUMN account_id INTEGER REFERENCES accounts(id)")
        db.execSQL("ALTER TABLE entries ADD COLUMN destination_id INTEGER REFERENCES accounts(id)")
        db.execSQL("ALTER TABLE entries ADD COLUMN subcategory TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE entries ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE entries ADD COLUMN tags TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE categories ADD COLUMN subcategory TEXT NOT NULL DEFAULT ''")
        db.execSQL(
            """CREATE TABLE sms_sources (
                sms_key TEXT PRIMARY KEY, entry_id INTEGER REFERENCES entries(id) ON DELETE SET NULL,
                reference TEXT, suffix TEXT, direction TEXT NOT NULL, received_at INTEGER NOT NULL
            )""",
        )
        db.execSQL(
            """INSERT INTO sms_sources (sms_key, entry_id, reference, direction, received_at)
                SELECT sms_key, id, CASE WHEN sms_key LIKE 'kotak:%'
                    THEN substr(sms_key, length(direction) + 8) END, direction, time
                FROM entries WHERE sms_key IS NOT NULL""",
        )
        db.execSQL("CREATE INDEX sms_entry_id ON sms_sources(entry_id)")
        db.execSQL("CREATE INDEX sms_suffix ON sms_sources(suffix)")
        db.execSQL(
            """CREATE TABLE kotak_accounts (
                suffix TEXT PRIMARY KEY, account_id INTEGER NOT NULL REFERENCES accounts(id)
            )""",
        )
        db.execSQL(
            """CREATE TABLE receipts (
                id TEXT PRIMARY KEY, entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE,
                name TEXT NOT NULL
            )""",
        )
        db.execSQL("CREATE INDEX receipt_entry_id ON receipts(entry_id)")
    }

    @Synchronized
    fun refresh() {
        val db = readableDatabase
        val accounts = db.queryRows(
            "SELECT id, name, type, opening_paise, opening_date, archived FROM accounts ORDER BY archived, name, id",
        ) {
            Account(getLong(0), getString(1), AccountType.valueOf(getString(2)), nullableLong(3),
                getString(4)?.let(LocalDate::parse), getInt(5) != 0)
        }
        val alerts = db.queryRows(
            "SELECT entry_id, sms_key, reference, suffix, direction, received_at FROM sms_sources WHERE entry_id IS NOT NULL ORDER BY rowid",
        ) { getLong(0) to SmsSource(getString(1), getString(2), getString(3), Direction.valueOf(getString(4)), getLong(5)) }
            .groupBy({ it.first }, { it.second })
        val receipts = db.queryRows("SELECT entry_id, id, name FROM receipts ORDER BY rowid") {
            getLong(0) to Receipt(getString(1), getString(2))
        }.groupBy({ it.first }, { it.second })
        val entries = db.queryRows(
            """SELECT id, paise, direction, party, category, time, account_id, destination_id,
                subcategory, notes, tags FROM entries ORDER BY time DESC, id DESC""",
        ) {
            val id = getLong(0)
            val tags = JSONArray(getString(10))
            val details = EntryDetails(
                getLong(1), Direction.valueOf(getString(2)), getString(3), Category(getString(4), getString(8)),
                getLong(5), nullableLong(6), nullableLong(7), getString(9), List(tags.length(), tags::getString),
            )
            Transaction(id, details, alerts[id].orEmpty(), receipts[id].orEmpty())
        }
        mutableSnapshot.value = LedgerSnapshot(entries, accounts)
    }

    @Synchronized
    fun save(id: Long?, input: EntryDetails, useLearnedCategory: Boolean = false): Long = write { db ->
        val details = if (useLearnedCategory && input.category.name.isBlank()) {
            input.copy(category = learnedCategory(db, input.party, input.direction))
        } else input
        val current = id?.let(::requireEntry)
        val previous = current?.details
        require(previous?.direction != Direction.TRANSFER || details.direction == Direction.TRANSFER)
        require(current == null || current.alerts.isEmpty() || details.direction == current.details.direction)
        val savedId = if (id == null) db.insertOrThrow("entries", null, details.values()) else {
            check(db.update("entries", details.values(), "id = ?", arrayOf(id.toString())) == 1)
            id
        }
        val category = Category(input.category.name.trim(), input.category.subcategory.trim())
        val categoryChoiceChanged = previous == null || previous.category != category ||
            previous.direction != details.direction || counterpartyKey(previous.party) != counterpartyKey(details.party)
        if (category.name.isNotBlank() && categoryChoiceChanged) remember(db, details)
        savedId
    }

    @Synchronized
    fun capture(payment: KotakPayment, time: Long, key: String) = write { db ->
        val existing = db.queryRows("SELECT 1 FROM sms_sources WHERE sms_key = ?", arrayOf(key)) { getInt(0) }
        if (existing.isNotEmpty()) return@write
        val account = db.queryRows(
            """SELECT a.id FROM kotak_accounts k JOIN accounts a ON a.id = k.account_id
                WHERE k.suffix = ? AND a.archived = 0""",
            arrayOf(payment.accountSuffix.orEmpty()),
        ) { getLong(0) }.firstOrNull()
        val entry = EntryDetails(
            payment.amount, payment.direction, payment.counterparty,
            learnedCategory(db, payment.counterparty, payment.direction), time, account,
        )
        val id = db.insertOrThrow("entries", null, entry.values())
        db.insertOrThrow(
            "sms_sources", null,
            contentValuesOf("sms_key" to key, "entry_id" to id, "reference" to payment.reference,
                "suffix" to payment.accountSuffix, "direction" to payment.direction.name, "received_at" to time),
        )
    }

    @Synchronized
    fun categorize(id: Long, category: Category) = write { db ->
        val entry = requireEntry(id).details
        require(entry.direction != Direction.TRANSFER && category.name.isNotBlank())
        db.update("entries", contentValuesOf("category" to category.name.trim(),
            "subcategory" to category.subcategory.trim()), "id = ?", arrayOf(id.toString()))
        remember(db, entry.copy(category = category))
    }

    @Synchronized
    fun assignAccount(id: Long, accountId: Long, rememberKotak: Boolean) = write { db ->
        val entry = requireEntry(id)
        require(entry.details.direction != Direction.TRANSFER)
        require(snapshot.value.accounts.any { it.id == accountId && !it.archived })
        db.update("entries", contentValuesOf("account_id" to accountId), "id = ?", arrayOf(id.toString()))
        val alert = entry.alerts.singleOrNull()
        if (alert != null && rememberKotak) {
            val key = alert.suffix.orEmpty()
            db.insertWithOnConflict("kotak_accounts", null,
                contentValuesOf("suffix" to key, "account_id" to accountId), SQLiteDatabase.CONFLICT_REPLACE)
            if (key.isNotEmpty()) {
                db.execSQL(
                    """UPDATE entries SET account_id = ? WHERE account_id IS NULL AND direction <> 'TRANSFER'
                        AND id IN (SELECT entry_id FROM sms_sources WHERE suffix = ?)""",
                    arrayOf(accountId, key),
                )
            }
        }
    }

    @Synchronized
    fun makeTransfer(id: Long, from: Long, to: Long, matchingId: Long?) = write { db ->
        val main = requireEntry(id)
        require(main.alerts.isNotEmpty())
        val matching = matchingId?.let(::requireEntry)
        require(matching == null || matchingAlerts(main, listOf(matching)).isNotEmpty())
        val matchingDetails = matching?.details
        val details = main.details
        fun expectedAccount(direction: Direction): Long = if (direction == Direction.INCOME) to else from
        if (details.direction != Direction.TRANSFER) {
            require(details.accountId == null || details.accountId == expectedAccount(details.direction))
        } else {
            require(details.accountId == from && details.destinationId == to)
            require(matching != null && main.alerts.none { it.direction == matching.details.direction })
        }
        if (matchingDetails != null) {
            require(matchingDetails.accountId == null || matchingDetails.accountId == expectedAccount(matchingDetails.direction))
        }
        val notes = listOfNotNull(details.notes.takeIf(String::isNotBlank),
            matchingDetails?.notes?.takeIf(String::isNotBlank)).distinct().joinToString("\n\n")
        val transfer = details.copy(direction = Direction.TRANSFER, accountId = from, destinationId = to,
            notes = notes, tags = distinctTags(details.tags + matchingDetails?.tags.orEmpty()))
        db.update("entries", transfer.values(), "id = ?", arrayOf(id.toString()))
        if (matching != null) {
            val newParent = contentValuesOf("entry_id" to id)
            val oldParent = arrayOf(matching.id.toString())
            db.update("sms_sources", newParent, "entry_id = ?", oldParent)
            db.update("receipts", newParent, "entry_id = ?", oldParent)
            db.delete("entries", "id = ?", oldParent)
        }
    }

    @Synchronized
    fun saveAccount(id: Long?, name: String, type: AccountType, opening: Long?, date: LocalDate?) = write { db ->
        require(name.isNotBlank() && ((opening == null) == (date == null)))
        require(snapshot.value.accounts.none { it.id != id && it.name.equals(name.trim(), ignoreCase = true) }) {
            "An account with that name already exists."
        }
        val values = contentValuesOf("name" to name.trim(), "type" to type.name,
            "opening_paise" to opening, "opening_date" to date?.toString())
        if (id == null) db.insertOrThrow("accounts", null, values)
        else check(db.update("accounts", values, "id = ?", arrayOf(id.toString())) == 1)
    }

    @Synchronized
    fun archive(id: Long, archived: Boolean) = write { db ->
        db.update("accounts", contentValuesOf("archived" to archived), "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun addReceipt(id: Long, receipt: Receipt) = write { db ->
        db.insertOrThrow("receipts", null, contentValuesOf("id" to receipt.id, "entry_id" to id, "name" to receipt.name))
    }

    @Synchronized
    fun removeReceipt(entryId: Long, receiptId: String) = write { db ->
        db.delete("receipts", "entry_id = ? AND id = ?", arrayOf(entryId.toString(), receiptId)) == 1
    }

    @Synchronized
    fun delete(id: Long): List<Receipt> = write { db ->
        val receipts = requireEntry(id).receipts
        db.delete("entries", "id = ?", arrayOf(id.toString()))
        receipts
    }

    private fun requireEntry(id: Long): Transaction =
        checkNotNull(snapshot.value.transactions.firstOrNull { it.id == id }) { "Transaction no longer exists." }

    private fun EntryDetails.values(): ContentValues {
        require(paise > 0)
        if (direction == Direction.TRANSFER) require(accountId != null && destinationId != null && accountId != destinationId)
        else require(destinationId == null)
        return contentValuesOf(
            "paise" to paise, "direction" to direction.name, "party" to party.trim(), "category" to category.name.trim(),
            "subcategory" to category.subcategory.trim().takeIf { category.name.isNotBlank() }.orEmpty(),
            "time" to time, "account_id" to accountId, "destination_id" to destinationId, "notes" to notes.trim(),
            "tags" to JSONArray(distinctTags(tags)).toString(),
        )
    }

    private fun learnedCategory(db: SQLiteDatabase, party: String, direction: Direction): Category {
        if (party.isBlank()) return Category()
        return db.queryRows(
            "SELECT category, subcategory FROM categories WHERE party = ? AND direction = ?",
            arrayOf(counterpartyKey(party), direction.name),
        ) { Category(getString(0), getString(1)) }.firstOrNull() ?: Category()
    }

    private fun remember(db: SQLiteDatabase, entry: EntryDetails) {
        if (entry.party.isBlank() || entry.category.name.isBlank() || entry.direction == Direction.TRANSFER) return
        db.insertWithOnConflict("categories", null, contentValuesOf(
            "party" to counterpartyKey(entry.party), "direction" to entry.direction.name,
            "category" to entry.category.name.trim(), "subcategory" to entry.category.subcategory.trim(),
        ), SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun <T> write(action: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        val result = try {
            action(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        refresh()
        return result
    }

    companion object {
        @Volatile private var instance: Ledger? = null

        fun of(context: Context): Ledger = instance ?: synchronized(this) {
            instance ?: Ledger(context).also { instance = it }
        }

        internal fun forDatabase(context: Context, name: String): Ledger = Ledger(context, name)
    }
}

private fun Cursor.nullableLong(column: Int): Long? = if (isNull(column)) null else getLong(column)

private inline fun <T> SQLiteDatabase.queryRows(
    sql: String, args: Array<String>? = null, row: Cursor.() -> T,
): List<T> = rawQuery(sql, args).use { cursor ->
    buildList { while (cursor.moveToNext()) add(cursor.row()) }
}
