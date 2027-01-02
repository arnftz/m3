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
import java.io.File
import java.time.LocalDate
import kotlin.math.abs

internal class Ledger private constructor(
    context: Context,
    name: String,
    /** Where the receipt photos of this database live. */
    val receiptFiles: File,
) : SQLiteOpenHelper(context.applicationContext, name, null, SCHEMA) {

    private val databaseFile = context.applicationContext.getDatabasePath(name)
    private val replaced = File(databaseFile.path + ".old")
    private val replacedReceipts = File(receiptFiles.path + ".old")
    private val restoring = File(databaseFile.path + ".restoring")
    private val undos = mutableMapOf<String, Undo>()
    private val createdAccounts = mutableSetOf<Long>()

    private val mutableSnapshot = MutableStateFlow(LedgerSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()
    private var loaded = false
    private var onChange: (() -> Unit)? = null

    // Runs before the database is first opened.
    init {
        rollBackRestore()
    }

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
        upgradeToNotes(db)
        upgradeToPayees(db)
        upgradeToSources(db)
        upgradeToPlans(db)
        upgradeToOutings(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) upgradeToDetails(db)
        if (oldVersion < 3) upgradeToNotes(db)
        if (oldVersion < 4) upgradeToPayees(db)
        if (oldVersion < 5) upgradeToSources(db)
        if (oldVersion < 6) upgradeToPlans(db)
        if (oldVersion < 7) upgradeToOutings(db)
    }

    /** Only the first part of a split payment carries `outing_id`, so the others can be written again freely. */
    private fun upgradeToOutings(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE outings (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
        db.execSQL("ALTER TABLE entries ADD COLUMN outing_id INTEGER REFERENCES outings(id) ON DELETE SET NULL")
        db.execSQL("CREATE INDEX entry_outing_id ON entries(outing_id)")
    }

    /** Everything splits, refunds, goals, balance checks, budgets and repeats need, so one upgrade covers them all. */
    private fun upgradeToPlans(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE entries ADD COLUMN split_of INTEGER REFERENCES entries(id) ON DELETE CASCADE")
        db.execSQL("ALTER TABLE entries ADD COLUMN refund_of INTEGER REFERENCES entries(id) ON DELETE SET NULL")
        db.execSQL("CREATE INDEX entry_split_of ON entries(split_of)")
        db.execSQL("CREATE INDEX entry_refund_of ON entries(refund_of)")
        db.execSQL("ALTER TABLE accounts ADD COLUMN goal_paise INTEGER")
        db.execSQL("ALTER TABLE accounts ADD COLUMN goal_date TEXT")
        db.execSQL(
            """CREATE TABLE balance_checks (id INTEGER PRIMARY KEY,
                account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
                time INTEGER NOT NULL, paise INTEGER NOT NULL)""",
        )
        db.execSQL("CREATE TABLE budgets (category TEXT PRIMARY KEY, paise INTEGER NOT NULL)")  // '' is all spending
        db.execSQL(
            """CREATE TABLE recurring (id INTEGER PRIMARY KEY, party TEXT NOT NULL, title TEXT NOT NULL,
                paise INTEGER NOT NULL, every TEXT NOT NULL, anchor TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 1,
                UNIQUE (party, every))""",
        )
    }

    /** `payment` is the first alert's key on every later alert about the same payment. */
    private fun upgradeToSources(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE sms_sources ADD COLUMN payment TEXT")
    }

    private fun upgradeToPayees(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE payee_accounts (
                party TEXT PRIMARY KEY, account_id INTEGER NOT NULL REFERENCES accounts(id)
            )""",
        )
        db.execSQL("ALTER TABLE sms_sources ADD COLUMN paise INTEGER")
    }

    private fun upgradeToNotes(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE entries ADD COLUMN note TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE entries ADD COLUMN import_key TEXT")
        db.execSQL("CREATE UNIQUE INDEX entry_import_key ON entries(import_key)")
        db.execSQL(
            """CREATE TABLE category_options (
                id INTEGER PRIMARY KEY, direction TEXT NOT NULL, name TEXT NOT NULL COLLATE NOCASE,
                subcategory TEXT NOT NULL DEFAULT '' COLLATE NOCASE, UNIQUE (direction, name, subcategory)
            )""",
        )
        for ((direction, categories) in defaultCategories) for (category in categories) offer(db, direction, category)
        db.execSQL(
            """INSERT OR IGNORE INTO category_options (direction, name, subcategory)
                SELECT DISTINCT direction, category, subcategory FROM entries
                WHERE category <> '' AND direction <> 'TRANSFER'""",
        )
    }

    private fun offer(db: SQLiteDatabase, direction: Direction, category: Category) {
        if (category.name.isBlank() || direction == Direction.TRANSFER) return
        db.insertWithOnConflict("category_options", null, contentValuesOf("direction" to direction.name,
            "name" to category.name.trim(), "subcategory" to category.subcategory.trim()), SQLiteDatabase.CONFLICT_IGNORE)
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
            """SELECT id, name, type, opening_paise, opening_date, archived, goal_paise, goal_date FROM accounts
                ORDER BY archived, name, id""",
        ) {
            Account(getLong(0), getString(1), AccountType.valueOf(getString(2)), nullableLong(3),
                getString(4)?.let(LocalDate::parse), getInt(5) != 0, nullableLong(6), getString(7)?.let(LocalDate::parse))
        }
        val alerts = db.queryRows(
            """SELECT entry_id, sms_key, reference, suffix, direction, received_at, paise FROM sms_sources
                WHERE entry_id IS NOT NULL ORDER BY rowid""",
        ) {
            getLong(0) to SmsSource(getString(1), getString(2), getString(3), Direction.valueOf(getString(4)), getLong(5),
                nullableLong(6))
        }
            .groupBy({ it.first }, { it.second })
        val receipts = db.queryRows("SELECT entry_id, id, name FROM receipts ORDER BY rowid") {
            getLong(0) to Receipt(getString(1), getString(2))
        }.groupBy({ it.first }, { it.second })
        val entries = db.queryRows(
            """SELECT id, paise, direction, party, category, time, account_id, destination_id,
                subcategory, notes, tags, note, split_of, refund_of, outing_id FROM entries ORDER BY time DESC, id DESC""",
        ) {
            val id = getLong(0)
            val tags = JSONArray(getString(10))
            val details = EntryDetails(
                getLong(1), Direction.valueOf(getString(2)), getString(3), Category(getString(4), getString(8)),
                getLong(5), nullableLong(6), nullableLong(7), getString(9), List(tags.length(), tags::getString), getString(11),
            )
            Transaction(id, details, alerts[id].orEmpty(), receipts[id].orEmpty(), nullableLong(12), nullableLong(13),
                outing = nullableLong(14))
        }.let { all ->
            val outings = all.associate { it.id to it.outing }
            all.map { if (it.splitOf == null) it else it.copy(outing = outings[it.splitOf]) }
        }
        val options = db.queryRows("SELECT direction, name, subcategory FROM category_options ORDER BY id") {
            Direction.valueOf(getString(0)) to Category(getString(1), getString(2))
        }.groupBy({ it.first }, { it.second })
        val payees = db.queryRows("SELECT party, account_id FROM payee_accounts") { getString(0) to getLong(1) }.toMap()
        val checks = db.queryRows("SELECT id, account_id, time, paise FROM balance_checks ORDER BY time, id") {
            BalanceCheck(getLong(0), getLong(1), getLong(2), getLong(3))
        }
        val budgets = db.queryRows("SELECT category, paise FROM budgets") { getString(0) to getLong(1) }.toMap()
        val recurring = db.queryRows("SELECT id, party, title, paise, every, anchor, active FROM recurring ORDER BY id") {
            RecurringRule(getLong(0), getString(1), getString(2), getLong(3), Every.valueOf(getString(4)),
                LocalDate.parse(getString(5)), getInt(6) != 0)
        }
        val outings = db.queryRows("SELECT id, name FROM outings ORDER BY id") { Outing(getLong(0), getString(1)) }
        mutableSnapshot.value =
            LedgerSnapshot(applyRefunds(entries), accounts, options, payees, checks, budgets, recurring, outings,
                loaded = true)
        loaded = true
    }

    @Synchronized
    fun save(id: Long?, input: EntryDetails, useLearnedCategory: Boolean = false): Long = write { db ->
        val details = if (useLearnedCategory && input.category.name.isBlank()) {
            input.copy(category = learnedCategory(db, input.party, input.direction))
        } else input
        val current = id?.let(::requireEntry)
        val previous = current?.details
        if (current != null && inSplit(current)) keepSplit(db, current, details)
        require(previous?.direction != Direction.TRANSFER || details.direction == Direction.TRANSFER)
        require(current == null || current.alerts.isEmpty() || details.direction == current.details.direction)
        if (id != null && previous?.direction != details.direction) dropRefundLinks(db, id)
        val savedId = if (id == null) db.insertOrThrow("entries", null, details.values()) else {
            check(db.update("entries", details.values(), "id = ?", arrayOf(id.toString())) == 1)
            id
        }
        val category = Category(input.category.name.trim(), input.category.subcategory.trim())
        val categoryChoiceChanged = previous == null || previous.category != category ||
            previous.direction != details.direction || counterpartyKey(previous.party) != counterpartyKey(details.party)
        if (category.name.isNotBlank() && categoryChoiceChanged) rememberSpending(db, details)
        offer(db, details.direction, category)
        savedId
    }

    /**
     * Returns the new entry's id, or null when the payment was already recorded. The SMS, Kotak811 and Google Pay
     * can each report the same payment; the later ones only fill in what the first left out.
     */
    @Synchronized
    fun capture(payment: KotakPayment, time: Long, key: String, accountId: Long? = null): Long? = write { db ->
        if (alreadyHeard(db, key, time)) return@write null
        val source = contentValuesOf("sms_key" to key, "reference" to payment.reference, "suffix" to payment.accountSuffix,
            "direction" to payment.direction.name, "received_at" to time, "paise" to payment.amount)
        val known = if (AlertSource.ofKey(key) == AlertSource.HAND) null else knownPayment(db, payment, time, key)
        if (known != null) {
            source.put("payment", known.payment)
            source.put("entry_id", known.entryId)
            db.insertOrThrow("sms_sources", null, source)
            // The entry can be gone; the alert is still kept so the payment does not come back.
            snapshot.value.transactions.firstOrNull { it.id == known.entryId }?.let { addMissing(db, it, payment, key, time) }
            return@write null
        }
        // Money to a friend or savings is only suggested, so it stays unfinished until the owner says so.
        val category = if (payeeAccount(db, payment.counterparty) != null) Category()
        else learnedCategory(db, payment.counterparty, payment.direction)
        val account = accountId ?: suffixAccount(db, payment.accountSuffix.orEmpty())
            ?: if (payment.accountSuffix == null && AlertSource.ofKey(key) != AlertSource.SMS) onlyBank(db) else null
        val entry = EntryDetails(payment.amount, payment.direction, payment.counterparty, category, time, account)
        val id = db.insertOrThrow("entries", null, entry.values())
        source.put("entry_id", id)
        db.insertOrThrow("sms_sources", null, source)
        id
    }

    /** An app can post the same notification again with a new time, for example after changing its icon. */
    private fun alreadyHeard(db: SQLiteDatabase, key: String, time: Long): Boolean {
        if (db.queryRows("SELECT 1 FROM sms_sources WHERE sms_key = ?", arrayOf(key)) { getInt(0) }.isNotEmpty()) return true
        val app = AlertSource.ofKey(key)
        if (app == AlertSource.SMS || !key.startsWith("${app.prefix}id:")) return false
        val same = key.substringBeforeLast(':') + ":"
        return db.queryRows(
            "SELECT 1 FROM sms_sources WHERE substr(sms_key, 1, ${same.length}) = ? AND abs(received_at - $time) <= $REPEAT_MILLIS",
            arrayOf(same),
        ) { getInt(0) }.isNotEmpty()
    }

    private class Heard(
        val key: String, val payment: String, val entryId: Long?, val reference: String?, val suffix: String?,
        val paise: Long?, val time: Long, val party: String, val cash: Boolean,
    )

    /**
     * The payment this alert repeats, if another source already reported it. A source reports each payment once, so
     * two equal payments stay two entries, and an alert that matches several goes to the likeliest one.
     */
    private fun knownPayment(db: SQLiteDatabase, payment: KotakPayment, time: Long, key: String): Heard? {
        val source = AlertSource.ofKey(key)
        val name = counterpartyKey(payment.counterparty)
        val groups = db.queryRows(
            """SELECT s.sms_key, coalesce(s.payment, s.sms_key), s.entry_id, s.reference, s.suffix, coalesce(s.paise, e.paise), s.received_at,
                    coalesce(e.party, ''), coalesce(a.type, '') FROM sms_sources s
                LEFT JOIN entries e ON e.id = s.entry_id LEFT JOIN accounts a ON a.id = e.account_id
                WHERE s.direction = ? AND (abs(s.received_at - $time) <= 2 * $MATCH_MILLIS OR s.reference = ?)""",
            arrayOf(payment.direction.name, payment.reference.orEmpty()),
        ) {
            Heard(getString(0), getString(1), nullableLong(2), getString(3), getString(4), nullableLong(5), getLong(6),
                counterpartyKey(getString(7)), getString(8) == AccountType.CASH.name)
        }.groupBy { it.payment }.values.filter { alerts ->
            alerts.none { AlertSource.ofKey(it.key) == source } && alerts.any { it.paise == payment.amount } &&
                // Cash never reaches the bank, and something typed by mistake and deleted was not a payment.
                alerts.none { it.cash } && !alerts.all { it.entryId == null && AlertSource.ofKey(it.key) == AlertSource.HAND }
        }
        groups.firstOrNull { alerts -> payment.reference != null && alerts.any { it.reference == payment.reference } }
            ?.let { return it.first() }

        fun distance(alerts: List<Heard>) = alerts.minOf { abs(it.time - time) }
        return groups.filter { alerts ->
            val otherName = name.isNotEmpty() && alerts.first().party.isNotEmpty() && !sameName(name, alerts.first().party)
            alerts.none { differs(it.reference, payment.reference, bankOnly = true) || differs(it.suffix, payment.accountSuffix) } &&
                distance(alerts) <= if (otherName) OTHER_NAME_MILLIS else MATCH_MILLIS
        }.minWithOrNull(
            compareBy({ alerts -> name.isEmpty() || !sameName(name, alerts.first().party) }, { distance(it) }),
        )?.first()
    }

    /** Only the bank's 12-digit numbers can be compared; the apps also use ids of their own. */
    private fun differs(one: String?, other: String?, bankOnly: Boolean = false): Boolean =
        one != null && other != null && one != other && (!bankOnly || one.length == 12 && other.length == 12)

    private fun sameName(one: String, other: String): Boolean {
        fun words(name: String) = name.split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length > 2 }.toSet()
        return one == other || words(one).any { it in words(other) }
    }

    /** Fills blanks from a later alert, leaving everything the first alert or the owner already set. */
    private fun addMissing(db: SQLiteDatabase, entry: Transaction, payment: KotakPayment, key: String, time: Long) {
        // The parts of a split payment share the payee; their accounts were set by the split.
        if (inSplit(entry)) return nameSplit(db, entry, payment.counterparty)
        val transfer = entry.details.direction == Direction.TRANSFER
        val undoKey = entry.alerts.firstOrNull { it.key in undos }?.key
        var undo = undoKey?.let(undos::getValue)
        var details = entry.details
        if (details.party.isBlank() && payment.counterparty.isNotBlank()) {
            val party = payment.counterparty.trim()
            details = details.copy(party = party)
            undo = undo?.copy(
                before = undo.before.copy(details = undo.before.details.copy(party = party)),
                category = learnedCategory(db, party, payment.direction).takeIf { it.name.isNotBlank() },
                payee = payeeAccount(db, party),
            )
            if (!transfer && details.category.name.isNotBlank()) rememberSpending(db, details)
            else if (!transfer && payeeAccount(db, party) == null) {
                details = details.copy(category = learnedCategory(db, party, payment.direction))
            }
        }
        val suffix = payment.accountSuffix
        if (suffix != null && !transfer && entry.suffix == null) {
            val mapped = suffixAccount(db, suffix)
            val chosen = details.accountId
            when {
                mapped != null -> details = details.copy(accountId = chosen ?: mapped)
                // Nothing to learn from, or the owner picked the account by hand.
                chosen == null || entry.alerts.any { AlertSource.ofKey(it.key) == AlertSource.HAND } -> Unit
                // The first account ever: the owner named it for this payment, so these are its digits.
                db.queryRows("SELECT 1 FROM kotak_accounts LIMIT 1") { getInt(0) }.isEmpty() -> {
                    val assigned = db.queryRows(
                        """SELECT id FROM entries WHERE account_id IS NULL AND direction <> 'TRANSFER'
                            AND id IN (SELECT entry_id FROM sms_sources WHERE suffix = ?)""",
                        arrayOf(suffix),
                    ) { getLong(0) }
                    undo = undo?.copy(suffix = suffix, suffixAccount = null, mappedTo = chosen, assigned = assigned)
                    mapSuffix(db, suffix, chosen)
                }
                // Digits never seen before may be another account, so ask instead of guessing.
                else -> details = details.copy(accountId = null)
            }
        }
        if (details != entry.details) db.update("entries", details.values(), "id = ?", arrayOf(entry.id.toString()))
        if (undoKey != null && undo != null) {
            val added = SmsSource(key, payment.reference, suffix, payment.direction, time, payment.amount)
            undos[undoKey] = undo.copy(before = undo.before.copy(alerts = undo.before.alerts + added))
        }
    }

    private fun suffixAccount(db: SQLiteDatabase, suffix: String): Long? = db.queryRows(
        """SELECT a.id FROM kotak_accounts k JOIN accounts a ON a.id = k.account_id
            WHERE k.suffix = ? AND a.archived = 0""",
        arrayOf(suffix),
    ) { getLong(0) }.firstOrNull()

    /** App notifications rarely name the account. With a single bank account there is nothing to ask. */
    private fun onlyBank(db: SQLiteDatabase): Long? = db.queryRows(
        """SELECT id, id IN (SELECT account_id FROM kotak_accounts) FROM accounts WHERE archived = 0 AND type = 'BANK'""",
    ) { getLong(0) to (getInt(1) != 0) }.singleOrNull()?.takeIf { it.second }?.first

    /**
     * Applies the popup's choices. Row ids can be reused, so the alert key must still belong to the entry.
     * Returns false when the entry has since been deleted, merged or turned into a transfer.
     */
    @Synchronized
    fun completePayment(id: Long, key: String, category: Category, note: String, accountId: Long?): Boolean = write { db ->
        val entry = findPayment(id, key)?.takeUnless(::inSplit) ?: return@write false
        require(category.name.isNotBlank())
        require(accountId == null || snapshot.value.accounts.any { it.id == accountId })
        val details = entry.details.copy(category = category, note = note, accountId = accountId ?: entry.details.accountId)
        val suffix = entry.suffix
        val mapping = suffix.takeIf { accountId != null && entry.details.accountId == null }
        val undo = undos[key] ?: undoState(db, entry, mapping, accountId)
        db.update("entries", details.values(), "id = ?", arrayOf(id.toString()))
        rememberSpending(db, details)
        offer(db, details.direction, category)
        if (accountId != null && mapping != null) mapSuffix(db, mapping, accountId)
        undos[key] = undo
        true
    }

    /**
     * Records a payment as money moved to or from a friend or savings account, and remembers that for the payee.
     * Money sent goes from the bank account to the other one, money received the opposite way.
     */
    @Synchronized
    fun completeAsTransfer(
        id: Long, key: String, bankAccountId: Long, otherName: String, otherType: AccountType, note: String,
    ): Boolean = write { db ->
        val entry = findPayment(id, key)?.takeUnless(::inSplit) ?: return@write false
        require(otherType == AccountType.DEBT || otherType == AccountType.SAVINGS)
        val name = otherName.trim()
        require(name.isNotEmpty()) { "Enter a name." }
        require(snapshot.value.accounts.any { it.id == bankAccountId })
        val existing = snapshot.value.accounts.firstOrNull { it.name.equals(name, ignoreCase = true) }
        require(existing == null || existing.type == otherType) {
            "${existing?.name} is already a ${existing?.type?.label?.lowercase()} account. Use another name."
        }
        require(existing?.id != bankAccountId) { "Choose a different bank account." }
        val suffix = entry.suffix
        val mapping = suffix.takeIf { entry.details.accountId == null }
        var undo = undos[key] ?: undoState(db, entry, mapping, bankAccountId)
        val other = existing?.id ?: db.insertOrThrow("accounts", null,
            contentValuesOf("name" to name, "type" to otherType.name)).also { createdAccounts += it }
        if (existing?.archived == true) {
            db.update("accounts", contentValuesOf("archived" to false), "id = ?", arrayOf(other.toString()))
            undo = undo.copy(archived = other)
        }
        val received = entry.details.direction == Direction.INCOME
        val transfer = entry.details.copy(
            direction = Direction.TRANSFER, category = Category(), note = note,
            accountId = if (received) other else bankAccountId,
            destinationId = if (received) bankAccountId else other,
        )
        db.update("entries", transfer.values(), "id = ?", arrayOf(id.toString()))
        dropRefundLinks(db, id)
        val party = counterpartyKey(entry.details.party)
        if (party.isNotEmpty()) {
            db.insertWithOnConflict("payee_accounts", null,
                contentValuesOf("party" to party, "account_id" to other), SQLiteDatabase.CONFLICT_REPLACE)
            db.delete("categories", "party = ? AND direction = ?", arrayOf(party, entry.details.direction.name))
        }
        if (mapping != null) mapSuffix(db, mapping, bankAccountId)
        undos[key] = undo
        true
    }

    /** The entry as it was before the popup first saved it, while that save can still be undone. */
    @Synchronized
    fun beforeSave(key: String): Transaction? = undos[key]?.before

    @Synchronized
    fun forgetUndo(key: String) {
        undos.remove(key)
    }

    /**
     * Puts a saved payment and the rules learned from it back. Returns false, changing nothing, when the entry
     * no longer has exactly the alerts it had, or this process no longer knows what was saved.
     */
    @Synchronized
    fun undoPayment(shown: Transaction, key: String): Boolean = write { db ->
        val undo = undos[key]?.takeIf { it.before.id == shown.id } ?: return@write false
        val before = undo.before
        val current = snapshot.value.transactions.firstOrNull { it.id == before.id } ?: return@write false
        if (inSplit(current)) return@write false
        val keys = current.alerts.map { it.key }
        if (key !in keys || keys.toSet() != before.alerts.map { it.key }.toSet()) return@write false
        db.update("entries", before.details.values(), "id = ?", arrayOf(before.id.toString()))
        val party = counterpartyKey(before.details.party)
        if (party.isNotEmpty()) {
            val direction = before.details.direction.name
            db.delete("categories", "party = ? AND direction = ?", arrayOf(party, direction))
            undo.category?.let {
                db.insertOrThrow("categories", null, contentValuesOf("party" to party, "direction" to direction,
                    "category" to it.name, "subcategory" to it.subcategory))
            }
            db.delete("payee_accounts", "party = ?", arrayOf(party))
            undo.payee?.let {
                db.insertOrThrow("payee_accounts", null, contentValuesOf("party" to party, "account_id" to it))
            }
        }
        if (undo.suffix != null) {
            // A mapping changed somewhere else since the save is left alone.
            val unchanged = db.delete("kotak_accounts", "suffix = ? AND account_id = ?",
                arrayOf(undo.suffix, undo.mappedTo.toString())) == 1
            if (unchanged) undo.suffixAccount?.let {
                db.insertOrThrow("kotak_accounts", null, contentValuesOf("suffix" to undo.suffix, "account_id" to it))
            }
            for (other in undo.assigned) db.execSQL(
                """UPDATE entries SET account_id = NULL WHERE id = ? AND account_id = ? AND direction <> 'TRANSFER'
                    AND id IN (SELECT entry_id FROM sms_sources WHERE suffix = ?)""",
                arrayOf(other, undo.mappedTo, undo.suffix),
            )
        }
        undo.archived?.let { db.update("accounts", contentValuesOf("archived" to true), "id = ?", arrayOf(it.toString())) }
        val touched = listOfNotNull(current.details.accountId, current.details.destinationId, undo.mappedTo)
        for (account in touched.distinct().filter { it in createdAccounts }) {
            val gone = db.delete(
                "accounts",
                """id = ? AND opening_paise IS NULL AND goal_paise IS NULL
                    AND id NOT IN (SELECT account_id FROM balance_checks)
                    AND id NOT IN (SELECT account_id FROM entries WHERE account_id IS NOT NULL)
                    AND id NOT IN (SELECT destination_id FROM entries WHERE destination_id IS NOT NULL)
                    AND id NOT IN (SELECT account_id FROM kotak_accounts)
                    AND id NOT IN (SELECT account_id FROM payee_accounts)""",
                arrayOf(account.toString()),
            )
            if (gone == 1) createdAccounts -= account
        }
        undos.remove(key)
        true
    }

    /** Changes only the note, for any kind of entry that still owns this alert. */
    @Synchronized
    fun setNote(id: Long, key: String, note: String): Boolean = write { db ->
        if (snapshot.value.transactions.none { entry -> entry.id == id && entry.alerts.any { it.key == key } }) {
            return@write false
        }
        db.update("entries", contentValuesOf("note" to note.trim()), "id = ?", arrayOf(id.toString())) == 1
    }

    private fun undoState(db: SQLiteDatabase, entry: Transaction, suffix: String?, mappedTo: Long?): Undo {
        val details = entry.details
        val category = learnedCategory(db, details.party, details.direction).takeIf { it.name.isNotBlank() }
        val payee = payeeAccount(db, details.party)
        if (suffix == null || mappedTo == null) return Undo(entry, category, payee)
        val suffixAccount = db.queryRows("SELECT account_id FROM kotak_accounts WHERE suffix = ?", arrayOf(suffix)) {
            getLong(0)
        }.firstOrNull()
        val assigned = if (suffix.isEmpty()) emptyList() else db.queryRows(
            """SELECT id FROM entries WHERE account_id IS NULL AND direction <> 'TRANSFER'
                AND id IN (SELECT entry_id FROM sms_sources WHERE suffix = ?)""",
            arrayOf(suffix),
        ) { getLong(0) }
        return Undo(entry, category, payee, suffix, suffixAccount, mappedTo, assigned)
    }

    private fun payeeAccount(db: SQLiteDatabase, party: String): Long? =
        if (party.isBlank()) null
        else db.queryRows("SELECT account_id FROM payee_accounts WHERE party = ?", arrayOf(counterpartyKey(party))) {
            getLong(0)
        }.firstOrNull()

    /** A category chosen by the owner: the payee is spending or income again, not a friend or savings. */
    private fun rememberSpending(db: SQLiteDatabase, entry: EntryDetails) {
        if (entry.direction == Direction.TRANSFER) return
        if (entry.party.isNotBlank()) db.delete("payee_accounts", "party = ?", arrayOf(counterpartyKey(entry.party)))
        remember(db, entry)
    }

    /**
     * Copies the whole database to [target] and returns the ids of its receipts. Closing the database first puts
     * every committed row in the one file, and no write can start while this holds the lock.
     */
    @Synchronized
    fun copyDatabase(target: File): List<String> {
        refresh()
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        close()
        check(File(databaseFile.path + "-wal").length() == 0L) { "The database is busy. Try again." }
        databaseFile.copyTo(target, overwrite = true)
        return snapshot.value.transactions.flatMap { entry -> entry.receipts.map { it.id } }
    }

    /**
     * Swaps in an already checked database and receipt folder. The current ones are kept aside until the new
     * database has loaded, and put back on any failure, including the process dying part way.
     */
    @Synchronized
    fun replaceData(database: File, receipts: File) {
        require(database.isFile && receipts.isDirectory)
        ensureLoaded()
        close()
        deleteDatabaseFiles(replaced)
        replacedReceipts.deleteRecursively()
        check(!replaced.exists() && !replacedReceipts.exists())
        restoring.createNewFile()
        try {
            moveDatabaseFiles(databaseFile, replaced)
            if (receiptFiles.exists()) check(receiptFiles.renameTo(replacedReceipts))
            moveDatabaseFiles(database, databaseFile)
            check(receipts.renameTo(receiptFiles))
            refresh()
            onChange?.invoke()
            check(restoring.delete())
        } catch (failure: Throwable) {
            close()
            rollBackRestore()
            refresh()
            throw failure
        }
        undos.clear()
        createdAccounts.clear()
        deleteDatabaseFiles(replaced)
        replacedReceipts.deleteRecursively()
    }

    private fun rollBackRestore() {
        if (!restoring.exists()) return
        if (replaced.exists()) deleteDatabaseFiles(databaseFile)
        moveDatabaseFiles(replaced, databaseFile)
        if (replacedReceipts.exists()) {
            receiptFiles.deleteRecursively()
            check(replacedReceipts.renameTo(receiptFiles))
        }
        restoring.delete()
    }

    private fun moveDatabaseFiles(from: File, to: File) {
        for (suffix in databaseSuffixes) {
            val file = File(from.path + suffix)
            if (file.exists()) check(file.renameTo(File(to.path + suffix))) { "Could not move the database." }
        }
    }

    private fun deleteDatabaseFiles(database: File) {
        for (suffix in databaseSuffixes) File(database.path + suffix).delete()
    }

    fun findPayment(id: Long, key: String): Transaction? = snapshot.value.transactions.firstOrNull { entry ->
        entry.id == id && entry.details.direction != Direction.TRANSFER && entry.alerts.any { it.key == key }
    }

    @Synchronized
    fun ensureLoaded() {
        if (!loaded) refresh()
    }

    /** Adds entries not imported or captured before. Returns how many were added. */
    @Synchronized
    fun importHistory(history: LedgerImport): Int = write { db ->
        val accountIds = snapshot.value.accounts.associate { it.name.lowercase() to it.id }.toMutableMap()
        for (account in history.accounts) {
            val id = accountIds.getOrPut(account.name.lowercase()) {
                db.insertOrThrow("accounts", null, contentValuesOf("name" to account.name, "type" to account.type.name,
                    "opening_paise" to account.openingPaise, "opening_date" to account.openingDate?.toString()))
            }
            if (account.kotakSuffix != null) mapSuffix(db, account.kotakSuffix, id)
        }
        fun accountId(name: String?) = name?.let { requireNotNull(accountIds[it.lowercase()]) { "Unknown account in import." } }
        var added = 0
        for (item in history.entries.sortedBy { it.details.time }) {
            val seen = db.queryRows("SELECT 1 FROM entries WHERE import_key = ?", arrayOf(item.key)) { getInt(0) } +
                db.queryRows("SELECT 1 FROM sms_sources WHERE sms_key = ?", arrayOf(item.alert?.key.orEmpty())) { getInt(0) }
            if (seen.isNotEmpty()) continue
            val details = item.details.copy(accountId = accountId(item.account), destinationId = accountId(item.destination))
            val id = db.insertOrThrow("entries", null, details.values().apply { put("import_key", item.key) })
            item.alert?.let {
                db.insertOrThrow("sms_sources", null, contentValuesOf("sms_key" to it.key, "entry_id" to id,
                    "reference" to it.reference, "suffix" to it.suffix, "direction" to it.direction.name, "received_at" to it.time))
            }
            remember(db, details)
            offer(db, details.direction, details.category)
            added++
        }
        added
    }

    private fun mapSuffix(db: SQLiteDatabase, suffix: String, accountId: Long) {
        db.insertWithOnConflict("kotak_accounts", null,
            contentValuesOf("suffix" to suffix, "account_id" to accountId), SQLiteDatabase.CONFLICT_REPLACE)
        if (suffix.isEmpty()) return
        db.execSQL(
            """UPDATE entries SET account_id = ? WHERE account_id IS NULL AND direction <> 'TRANSFER'
                AND id IN (SELECT entry_id FROM sms_sources WHERE suffix = ?)""",
            arrayOf(accountId, suffix),
        )
    }

    @Synchronized
    fun categorize(id: Long, category: Category) = write { db ->
        val entry = requireEntry(id).details
        require(entry.direction != Direction.TRANSFER && category.name.isNotBlank())
        db.update("entries", contentValuesOf("category" to category.name.trim(),
            "subcategory" to category.subcategory.trim()), "id = ?", arrayOf(id.toString()))
        rememberSpending(db, entry.copy(category = category))
        offer(db, entry.direction, category)
    }

    /** Says which purchase this money came back for, or with null that it is no refund. Teaches nothing. */
    @Synchronized
    fun linkRefund(incomeId: Long, expenseId: Long?) = write { db ->
        require(requireEntry(incomeId).details.direction == Direction.INCOME)
        require(expenseId == null || requireEntry(expenseId).details.direction == Direction.EXPENSE)
        db.update("entries", contentValuesOf("refund_of" to expenseId), "id = ?", arrayOf(incomeId.toString()))
    }

    /** An entry that changes direction is no longer a refund or a purchase, so no link may come back later. */
    private fun dropRefundLinks(db: SQLiteDatabase, id: Long) {
        db.execSQL("UPDATE entries SET refund_of = NULL WHERE id = ? OR refund_of = ?", arrayOf(id, id))
    }

    @Synchronized
    fun assignAccount(id: Long, accountId: Long, rememberKotak: Boolean) = write { db ->
        val entry = requireEntry(id)
        require(!inSplit(entry)) { "Undo the split before changing the account." }
        require(entry.details.direction != Direction.TRANSFER)
        require(snapshot.value.accounts.any { it.id == accountId && !it.archived })
        db.update("entries", contentValuesOf("account_id" to accountId), "id = ?", arrayOf(id.toString()))
        if (entry.alerts.isNotEmpty() && rememberKotak) mapSuffix(db, entry.suffix.orEmpty(), accountId)
    }

    @Synchronized
    fun makeTransfer(id: Long, from: Long, to: Long, matchingId: Long?) = write { db ->
        val main = requireEntry(id)
        require(main.alerts.isNotEmpty())
        val matching = matchingId?.let(::requireEntry)
        require(!inSplit(main) && (matching == null || !inSplit(matching))) { "A split payment can’t become a transfer." }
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
        dropRefundLinks(db, id)
        if (matching != null) {
            val newParent = contentValuesOf("entry_id" to id)
            val oldParent = arrayOf(matching.id.toString())
            db.update("sms_sources", newParent, "entry_id = ?", oldParent)
            db.update("receipts", newParent, "entry_id = ?", oldParent)
            if (main.outing == null && matching.outing != null) {
                db.update("entries", contentValuesOf("outing_id" to matching.outing), "id = ?", arrayOf(id.toString()))
            }
            db.delete("entries", "id = ?", oldParent)
            dropEmptyOutings(db)
        }
    }

    /** Groups exactly these payments under [name]; any part of a split stands for the whole payment. */
    @Synchronized
    fun saveOuting(id: Long?, name: String, entries: Set<Long>): Long = write { db ->
        require(name.isNotBlank()) { "Enter a name." }
        require(entries.isNotEmpty()) { "Choose at least one payment." }
        val members = entries.map { requireEntry(it).let { entry -> entry.splitOf ?: entry.id } }.toSet()
        val values = contentValuesOf("name" to name.trim())
        val outing = if (id == null) db.insertOrThrow("outings", null, values) else {
            check(db.update("outings", values, "id = ?", arrayOf(id.toString())) == 1)
            id
        }
        db.update("entries", contentValuesOf("outing_id" to null), "outing_id = ?", arrayOf(outing.toString()))
        for (member in members) {
            db.update("entries", contentValuesOf("outing_id" to outing), "id = ?", arrayOf(member.toString()))
        }
        dropEmptyOutings(db)
        outing
    }

    /** The payments stay. */
    @Synchronized
    fun removeOuting(id: Long) = write { db -> db.delete("outings", "id = ?", arrayOf(id.toString())) }

    private fun dropEmptyOutings(db: SQLiteDatabase) {
        db.execSQL("DELETE FROM outings WHERE id NOT IN (SELECT outing_id FROM entries WHERE outing_id IS NOT NULL)")
    }

    /** The account with this name, created as a bank account if there is none. */
    @Synchronized
    fun bankAccount(name: String): Long {
        fun find() = snapshot.value.accounts.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }?.id
        ensureLoaded()
        return find() ?: run {
            saveAccount(null, name, AccountType.BANK, null, null)
            checkNotNull(find()).also { createdAccounts += it }
        }
    }

    @Synchronized
    fun cashAccount(): Long {
        fun find() = snapshot.value.accounts.firstOrNull { it.type == AccountType.CASH && !it.archived }?.id
        ensureLoaded()
        return find() ?: run {
            val taken = snapshot.value.accounts.any { it.name.equals("Cash", ignoreCase = true) }
            saveAccount(null, if (taken) "Cash in hand" else "Cash", AccountType.CASH, null, null)
            checkNotNull(find())
        }
    }

    @Synchronized
    fun saveAccount(
        id: Long?, name: String, type: AccountType, opening: Long?, date: LocalDate?,
        goal: Long? = null, goalDate: LocalDate? = null,
    ) = write { db ->
        require(name.isNotBlank() && ((opening == null) == (date == null)))
        require(if (goal == null) goalDate == null else goal > 0)
        val saving = type == AccountType.SAVINGS
        require(snapshot.value.accounts.none { it.id != id && it.name.equals(name.trim(), ignoreCase = true) }) {
            "An account with that name already exists."
        }
        val values = contentValuesOf("name" to name.trim(), "type" to type.name,
            "opening_paise" to opening, "opening_date" to date?.toString(),
            "goal_paise" to goal.takeIf { saving }, "goal_date" to goalDate?.toString().takeIf { saving })
        if (id == null) db.insertOrThrow("accounts", null, values)
        else check(db.update("accounts", values, "id = ?", arrayOf(id.toString())) == 1)
    }

    /**
     * Keeps what the bank showed. An account with no opening balance gets one dated that day, worked back from the
     * day's activity so far, so the first check always matches.
     */
    @Synchronized
    fun checkBalance(accountId: Long, paise: Long, time: Long = System.currentTimeMillis()) = write { db ->
        val account = snapshot.value.accounts.first { it.id == accountId }
        require(account.type in checkable)
        if (account.openingPaise == null) {
            val date = localDate(time)
            val activity = snapshot.value.transactions.map { it.details }
                .filter { it.time <= time && localDate(it.time) == date }.sumOf { it.effectOn(accountId) }
            db.update("accounts", contentValuesOf("opening_paise" to paise - activity, "opening_date" to date.toString()),
                "id = ?", arrayOf(accountId.toString()))
        }
        db.insertOrThrow("balance_checks", null,
            contentValuesOf("account_id" to accountId, "time" to time, "paise" to paise))
    }

    /** Adds the one entry that makes a check match. It has no payee, so it teaches no rule. */
    @Synchronized
    fun adjustBalance(checkId: Long) = write { db ->
        val check = snapshot.value.checks.first { it.id == checkId }
        val account = snapshot.value.accounts.first { it.id == check.accountId }
        val difference = check.difference(account, snapshot.value.transactions).movePointRight(2).longValueExact()
        if (difference == 0L) return@write
        val direction = if (difference > 0) Direction.EXPENSE else Direction.INCOME
        val category = Category("Other", if (difference > 0) "Adjustment" else "")
        db.insertOrThrow("entries", null, EntryDetails(abs(difference), direction, "", category, check.time, account.id,
            note = "Balance adjustment").values())
        offer(db, direction, category)
    }

    /** A party has one rule. Saving replaces it, running again unless [active] is false. */
    @Synchronized
    fun saveRecurring(
        id: Long?, party: String, title: String, paise: Long, every: Every, anchor: LocalDate, active: Boolean = true,
    ) = write { db ->
        require(party.isNotBlank() && title.isNotBlank() && paise > 0)
        val target = id ?: snapshot.value.recurring.firstOrNull { it.party == party && it.every == every }?.id
        db.delete("recurring", "party = ? OR id = ?", arrayOf(party, (target ?: -1).toString()))
        db.insertOrThrow("recurring", null, contentValuesOf("id" to target, "party" to party, "title" to title.trim(),
            "paise" to paise, "every" to every.name, "anchor" to anchor.toString(), "active" to active))
    }

    @Synchronized
    fun setRecurringActive(id: Long, active: Boolean) = write { db ->
        db.update("recurring", contentValuesOf("active" to active), "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun deleteRecurring(id: Long) = write { db -> db.delete("recurring", "id = ?", arrayOf(id.toString())) }

    @Synchronized
    fun archive(id: Long, archived: Boolean) = write { db ->
        db.update("accounts", contentValuesOf("archived" to archived), "id = ?", arrayOf(id.toString()))
    }

    /**
     * Sets one monthly limit and returns the name it is stored under. "" is all spending. A new name also becomes an
     * expense category, so that payments can be sorted into it.
     */
    @Synchronized
    fun setBudget(name: String, paise: Long): String = write { db ->
        require(name.isEmpty() || name.isNotBlank()) { "Enter a category name." }
        require(paise > 0)
        val stored = if (name.isEmpty()) "" else storedName(expenseCategoryNames(snapshot.value), name.trim())
        offer(db, Direction.EXPENSE, Category(stored))
        db.insertWithOnConflict("budgets", null, contentValuesOf("category" to stored, "paise" to paise),
            SQLiteDatabase.CONFLICT_REPLACE)
        stored
    }

    @Synchronized
    fun removeBudget(name: String) = write { db -> db.delete("budgets", "category = ?", arrayOf(name)) }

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
        val entry = requireEntry(id)
        // Deleting any part deletes the whole payment: the first part cascades to the rest.
        val group = splitGroup(entry, snapshot.value.transactions).ifEmpty { listOf(entry) }
        db.delete("entries", "id = ?", arrayOf(group.first().id.toString()))
        dropEmptyOutings(db)
        group.flatMap { it.receipts }
    }

    /**
     * Divides a payment into [parts], or divides it again. [id] is any entry of the payment. The first entry keeps
     * the alerts, so one payment stays one payment; the others point to it. Nothing is learned about the payee.
     */
    @Synchronized
    fun split(id: Long, parts: List<SplitPart>) = write { db ->
        val entry = requireEntry(id)
        val members = splitGroup(entry, snapshot.value.transactions).ifEmpty { listOf(entry) }
        val root = members.first()
        val bank = root.details.accountId
        require(members.none { it.refunded > 0 }) { "Part of this payment was refunded, so it can’t be split again." }
        require(root.details.direction == Direction.EXPENSE && bank != null) { "Only an expense with an account can be split." }
        val ordered = orderParts(parts, members.sumOf { it.details.paise })
        keepAmount(db, root, members.sumOf { it.details.paise })
        moveReceipts(db, members)
        db.delete("entries", "split_of = ?", arrayOf(root.id.toString()))
        ordered.forEachIndexed { index, part ->
            val friend = part.friend?.trim()?.takeIf(String::isNotEmpty)
            val category = if (friend == null) part.category else Category()
            offer(db, Direction.EXPENSE, category)
            if (index == 0) {
                val details = root.details.copy(paise = part.paise, category = category,
                    note = part.note.ifBlank { root.details.note })
                db.update("entries", details.values(), "id = ?", arrayOf(root.id.toString()))
            } else {
                val destination = friend?.let { friendAccount(db, it, bank) }
                // The entry is new, but what was written on the same part before stays.
                val before = members.drop(1).map { it.details }
                    .firstOrNull { it.category == category && it.destinationId == destination }
                val details = EntryDetails(part.paise, if (friend == null) Direction.EXPENSE else Direction.TRANSFER,
                    root.details.party, category, root.details.time, bank, destination,
                    before?.notes.orEmpty(), before?.tags.orEmpty(), part.note)
                db.insertOrThrow("entries", null, details.values().apply { put("split_of", root.id) })
            }
        }
        // The popup's Undo would put back the full amount beside the other parts.
        root.alerts.forEach { undos.remove(it.key) }
    }

    /** Makes a split payment one entry again, with the first part's category. */
    @Synchronized
    fun unsplit(id: Long) = write { db ->
        val members = splitGroup(requireEntry(id), snapshot.value.transactions)
        require(members.isNotEmpty()) { "This payment isn’t split." }
        require(members.none { it.refunded > 0 }) { "Part of this payment was refunded, so the split can’t be undone." }
        val root = members.first()
        moveReceipts(db, members)
        db.delete("entries", "split_of = ?", arrayOf(root.id.toString()))
        db.update("entries", contentValuesOf("paise" to members.sumOf { it.details.paise }), "id = ?",
            arrayOf(root.id.toString()))
    }

    private fun inSplit(entry: Transaction): Boolean = entry.isSplit(snapshot.value.transactions)

    /** Alerts saved before amounts were kept would otherwise be compared with the first part's smaller amount. */
    private fun keepAmount(db: SQLiteDatabase, root: Transaction, paise: Long) {
        db.update("sms_sources", contentValuesOf("paise" to paise), "entry_id = ? AND paise IS NULL",
            arrayOf(root.id.toString()))
    }

    /** Receipts on the other parts would be deleted with them. */
    private fun moveReceipts(db: SQLiteDatabase, members: List<Transaction>) {
        for (part in members.drop(1)) db.update("receipts", contentValuesOf("entry_id" to members.first().id),
            "entry_id = ?", arrayOf(part.id.toString()))
    }

    private fun friendAccount(db: SQLiteDatabase, name: String, bank: Long): Long {
        val found = db.queryRows("SELECT id, name, type FROM accounts") {
            Triple(getLong(0), getString(1), AccountType.valueOf(getString(2)))
        }.firstOrNull { it.second.equals(name, ignoreCase = true) }
            ?: return db.insertOrThrow("accounts", null, contentValuesOf("name" to name, "type" to AccountType.DEBT.name))
        val (id, existing, type) = found
        require(type == AccountType.DEBT) { "$existing is already a ${type.label.lowercase()} account. Use another name." }
        require(id != bank) { "A payment can’t be lent from and to the same account." }
        db.update("accounts", contentValuesOf("archived" to false), "id = ?", arrayOf(id.toString()))
        return id
    }

    /** A part of a split can't change on its own in ways that change the whole payment. */
    private fun keepSplit(db: SQLiteDatabase, current: Transaction, details: EntryDetails) {
        val old = current.details
        require(details.paise == old.paise && details.direction == old.direction && details.accountId == old.accountId &&
            details.destinationId == old.destinationId) { "Use Edit split to change amounts or accounts." }
        if (details.time != old.time) {
            val root = (current.splitOf ?: current.id).toString()
            db.update("entries", contentValuesOf("time" to details.time), "id = ? OR split_of = ?", arrayOf(root, root))
        }
    }

    private fun nameSplit(db: SQLiteDatabase, entry: Transaction, party: String) {
        if (party.isBlank()) return
        val root = (entry.splitOf ?: entry.id).toString()
        db.update("entries", contentValuesOf("party" to party.trim()), "(id = ? OR split_of = ?) AND party = ''",
            arrayOf(root, root))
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
            "note" to note.trim(),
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
        ensureLoaded()
        val db = writableDatabase
        db.beginTransaction()
        val result = try {
            action(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        refresh()
        onChange?.invoke()
        return result
    }

    private data class Undo(
        val before: Transaction,
        val category: Category?,
        val payee: Long?,
        val suffix: String? = null,
        val suffixAccount: Long? = null,
        val mappedTo: Long? = null,
        val assigned: List<Long> = emptyList(),
        val archived: Long? = null,
    )

    companion object {
        const val SCHEMA = 7
        private const val REPEAT_MILLIS = 2 * 60 * 1000L
        private const val MATCH_MILLIS = 15 * 60 * 1000L
        private const val OTHER_NAME_MILLIS = 3 * 60 * 1000L
        private val databaseSuffixes = listOf("", "-journal", "-wal", "-shm")

        @Volatile private var instance: Ledger? = null

        fun of(context: Context): Ledger = instance ?: synchronized(this) {
            instance ?: Ledger(context, "ledger.db", File(context.applicationContext.filesDir, "receipts"))
                .also {
                    val app = context.applicationContext
                    it.onChange = {
                        QuickAddWidget.refresh(app)
                        BudgetAlerts.check(app)
                    }
                    instance = it
                }
        }

        /** A separate database with its own receipt folder, so it can never touch the real ones. */
        internal fun forDatabase(context: Context, name: String): Ledger =
            Ledger(context, name, File(context.getDatabasePath(name).path + "-receipts"))
    }
}

private fun Cursor.nullableLong(column: Int): Long? = if (isNull(column)) null else getLong(column)

private inline fun <T> SQLiteDatabase.queryRows(
    sql: String, args: Array<String>? = null, row: Cursor.() -> T,
): List<T> = rawQuery(sql, args).use { cursor ->
    buildList { while (cursor.moveToNext()) add(cursor.row()) }
}
