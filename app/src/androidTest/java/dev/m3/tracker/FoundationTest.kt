package dev.m3.tracker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.contentValuesOf
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun exerciseFoundation(context: Context, name: String) {
    exerciseRefunds(context, name)
    exerciseSchemaUpgrade(context, name)
    exerciseOldBackup(context, name)
    exerciseNewLinks(context, name)
    delete(context, name)
}

private fun at(date: LocalDate): Long = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** Writes what no screen writes yet, then has the ledger load it. */
private fun raw(context: Context, name: String, ledger: Ledger, change: (SQLiteDatabase) -> Unit) {
    SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
        db.setForeignKeyConstraintsEnabled(true)
        change(db)
    }
    ledger.refresh()
}

private fun link(db: SQLiteDatabase, column: String, from: Long, to: Long) {
    check(db.update("entries", contentValuesOf(column to to), "id = ?", arrayOf(from.toString())) == 1)
}

private fun exerciseRefunds(context: Context, name: String) {
    delete(context, name)
    val january = YearMonth.of(2025, 1)
    val february = YearMonth.of(2025, 2)
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Bank", AccountType.BANK, 10_00_000, LocalDate.of(2025, 1, 1))
        val bank = ledger.snapshot.value.accounts.single()
        fun add(paise: Long, direction: Direction, date: LocalDate, category: String = ""): Long = ledger.save(null,
            EntryDetails(paise, direction, "Demo Shop", Category(category), at(date), bank.id))
        fun entry(id: Long) = ledger.snapshot.value.transactions.first { it.id == id }
        fun month(month: YearMonth) = summarize(ledger.snapshot.value.transactions, month)

        val shoes = add(100_000, Direction.EXPENSE, LocalDate.of(2025, 1, 10), "Clothes")
        val lunch = add(20_000, Direction.EXPENSE, LocalDate.of(2025, 1, 11), "Food")
        val first = add(30_000, Direction.INCOME, LocalDate.of(2025, 2, 5))
        val second = add(90_000, Direction.INCOME, LocalDate.of(2025, 2, 6))
        val other = add(5_000, Direction.INCOME, LocalDate.of(2025, 2, 7))
        val balance = bank.trackedBalance(ledger.snapshot.value.transactions)
        check(entry(first).needsCategory)

        raw(context, name, ledger) { link(it, "refund_of", first, shoes) }
        check(entry(shoes).refunded == 30_000L && entry(shoes).spent == 70_000L && entry(shoes).received == 0L)
        check(entry(first).refundOf == shoes && entry(first).offset == 30_000L && entry(first).received == 0L)
        check(!entry(first).needsCategory && entry(first).spent == 0L)
        check(month(january).spent == 90_000L && month(january).days[9] == 70_000L)
        check(month(february).received == 95_000L && month(february).spent == 0L)

        // The second refund is bigger than what is left: the excess stays income.
        raw(context, name, ledger) { link(it, "refund_of", second, shoes) }
        check(entry(shoes).refunded == 100_000L && entry(shoes).spent == 0L)
        check(entry(first).offset == 30_000L && entry(second).offset == 70_000L && entry(second).received == 20_000L)
        check(month(january).spent == 20_000L && month(january).days[9] == 0L && month(january).days[10] == 20_000L)
        check(month(january).categories == listOf(CategorySpending("Food", 20_000, 1)))
        check(month(february).received == 25_000L)
        check(expenseTotal(ledger.snapshot.value.transactions) == 20_000L)

        // Income, and an entry that does not exist as an expense, cannot be refunded.
        raw(context, name, ledger) { link(it, "refund_of", other, first) }
        check(entry(other).refundOf == null && entry(other).received == 5_000L && entry(other).needsCategory)
        check(entry(first).refunded == 0L)
        // A link on an expense means nothing.
        raw(context, name, ledger) { link(it, "refund_of", lunch, shoes) }
        check(entry(lunch).refundOf == null && entry(lunch).spent == 20_000L)

        check(bank.trackedBalance(ledger.snapshot.value.transactions).compareTo(balance) == 0)
        check(balance.compareTo(BigDecimal("10050")) == 0)

        // Editing keeps the link, and deleting the purchase turns the refunds back into income.
        ledger.save(first, entry(first).details.copy(note = "Returned"))
        check(entry(first).refundOf == shoes)
        ledger.delete(shoes)
        check(entry(first).refundOf == null && entry(first).received == 30_000L && entry(second).received == 90_000L)
    }
}

private fun createOldSchema(db: SQLiteDatabase, version: Int) {
    createVersion2(db)
    listOf(
        "ALTER TABLE entries ADD COLUMN note TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE entries ADD COLUMN import_key TEXT",
        "CREATE UNIQUE INDEX entry_import_key ON entries(import_key)",
        """CREATE TABLE category_options (id INTEGER PRIMARY KEY, direction TEXT NOT NULL,
            name TEXT NOT NULL COLLATE NOCASE, subcategory TEXT NOT NULL DEFAULT '' COLLATE NOCASE,
            UNIQUE (direction, name, subcategory))""",
        "UPDATE entries SET note = 'kept note'",
        """CREATE TABLE payee_accounts (party TEXT PRIMARY KEY,
            account_id INTEGER NOT NULL REFERENCES accounts(id))""",
        "ALTER TABLE sms_sources ADD COLUMN paise INTEGER",
        "UPDATE sms_sources SET paise = 2500",
        "INSERT INTO payee_accounts VALUES ('demo friend', 1)",
    ).forEach(db::execSQL)
    if (version == 5) {
        db.execSQL("ALTER TABLE sms_sources ADD COLUMN payment TEXT")
        db.execSQL("UPDATE sms_sources SET payment = sms_key")
    }
    db.version = version
}

private fun checkOldData(snapshot: LedgerSnapshot) {
    val entry = snapshot.transactions.single()
    check(entry.id == 5L && entry.details.paise == 2_500L && entry.details.accountId == 1L)
    check(entry.details.category == Category("Food", "Mess") && entry.details.note == "kept note")
    check(entry.details.notes == "kept" && entry.details.tags == listOf("tag"))
    check(entry.alerts.single().let { it.key == "kotak:EXPENSE:423456789001" && it.paise == 2_500L })
    check(entry.receipts.single().id == "old-receipt")
    check(entry.splitOf == null && entry.refundOf == null && entry.spent == 2_500L)
    val account = snapshot.accounts.single()
    check(account.openingPaise == 9_000L && account.goalPaise == null && account.goalDate == null)
    check(snapshot.payeeAccounts == mapOf("demo friend" to 1L))
    check(snapshot.checks.isEmpty() && snapshot.budgets.isEmpty() && snapshot.recurring.isEmpty())
}

private fun exerciseSchemaUpgrade(context: Context, name: String) {
    for (version in 4..5) {
        delete(context, name)
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { createOldSchema(it, version) }
        Ledger.forDatabase(context, name).use { ledger ->
            ledger.refresh()
            checkOldData(ledger.snapshot.value)
            // The new tables and columns load.
            raw(context, name, ledger) { db ->
                db.execSQL("UPDATE accounts SET goal_paise = 50000, goal_date = '2025-08-01'")
                db.execSQL("INSERT INTO balance_checks VALUES (1, 1, 1700000000000, 6500)")
                db.execSQL("INSERT INTO budgets VALUES ('', 400000)")
                db.execSQL("INSERT INTO recurring VALUES (1, 'old shop', 'Rent', 2500, 'MONTH', '2025-01-31', 1)")
            }
            val snapshot = ledger.snapshot.value
            check(snapshot.accounts.single().let { it.goalPaise == 50_000L && it.goalDate == LocalDate.of(2025, 8, 1) })
            check(snapshot.checks == listOf(BalanceCheck(1, 1, 1_700_000_000_000L, 6_500)))
            check(snapshot.budgets == mapOf("" to 400_000L))
            check(snapshot.recurring ==
                listOf(RecurringRule(1, "old shop", "Rent", 2_500, Every.MONTH, LocalDate.of(2025, 1, 31), true)))
        }
    }
}

private fun exerciseOldBackup(context: Context, name: String) {
    delete(context, name)
    val source = File.createTempFile("version5-", ".db", context.cacheDir)
    val zip = try {
        source.delete()
        SQLiteDatabase.openOrCreateDatabase(source, null).use { createOldSchema(it, 5) }
        zipOf(mapOf("ledger.db" to source.readBytes(), "receipts/old-receipt" to "picture".toByteArray()))
    } finally {
        source.delete()
    }
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Replaced", AccountType.CASH, null, null)
        Backup.restore(context, ledger, ByteArrayInputStream(zip))
        checkOldData(ledger.snapshot.value)
        check(File(ledger.receiptFiles, "old-receipt").readText() == "picture")
    }
}

private fun exerciseNewLinks(context: Context, name: String) {
    delete(context, name)
    val date = LocalDate.of(2025, 3, 1)
    Ledger.forDatabase(context, name).use { ledger ->
        fun add(direction: Direction) =
            ledger.save(null, EntryDetails(1_000, direction, "Demo Shop", Category(), at(date)))
        fun ids() = ledger.snapshot.value.transactions.map { it.id }.toSet()
        val whole = add(Direction.EXPENSE)
        val part = add(Direction.EXPENSE)
        val purchase = add(Direction.EXPENSE)
        val refund = add(Direction.INCOME)
        raw(context, name, ledger) {
            link(it, "split_of", part, whole)
            link(it, "refund_of", refund, purchase)
        }
        check(ledger.snapshot.value.transactions.first { it.id == part }.splitOf == whole)
        ledger.delete(whole)
        check(ids() == setOf(purchase, refund))
        ledger.delete(purchase)
        check(ids() == setOf(refund))
        raw(context, name, ledger) { db ->
            db.rawQuery("SELECT refund_of FROM entries", null).use { check(it.moveToFirst() && it.isNull(0)) }
        }
    }
}
