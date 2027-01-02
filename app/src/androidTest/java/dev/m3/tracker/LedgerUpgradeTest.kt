package dev.m3.tracker

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class LedgerUpgradeTest : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val name = "ledger-test-${UUID.randomUUID()}.db"
        val result = runCatching {
            exerciseUpgrade(targetContext, name)
            exerciseReceipt(targetContext, name)
            exerciseMessages()
            exercisePopup(targetContext, name)
            exerciseImport(targetContext, name)
            exerciseLaterSchemas(targetContext, name)
            exerciseTransfers(targetContext, name)
            exerciseUndo(targetContext, name)
            exerciseAppAlerts()
            exerciseSources(targetContext, name)
            exerciseQuickAdd(targetContext, name)
            exercisePayLinks()
            exerciseScanner()
            exerciseFoundation(targetContext, name)
            exerciseBalanceCheck(targetContext, name)
            exerciseGoals(targetContext, name)
            exerciseTrends(targetContext, name)
            exerciseBudgets(targetContext, name)
            exerciseRecurring(targetContext, name)
            exerciseRefundLinks(targetContext, name)
            exerciseSplits(targetContext, name)
            exerciseOutings(targetContext, name)
            exerciseCombined(targetContext, name)
            exerciseBalance()
            exerciseFlow()
            exerciseInsights()
            exerciseBackup(targetContext, name)
            exerciseBackupFiles()
        }
        for (database in listOf(name, "$name-other")) delete(targetContext, database)
        val report = result.fold(
            {
                "Ledger migration, capture, account rules, transfers, cash flow, receipts, messages, popup, import, " +
                    "friends and savings, undo, app notifications, quick add, pay links, scanner, refunds, schema 7, balance checks, savings goals, trends, budgets, repeating payments, refund links, split payments, outings, balances, month flow, insights and backup passed.\n"
            },
            { it.stackTraceToString() },
        )
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", report) })
    }

    private fun exerciseUpgrade(context: Context, name: String) {
        val oldTime = 1_700_000_000_000L
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TABLE entries (id INTEGER PRIMARY KEY, paise INTEGER NOT NULL,
                direction TEXT NOT NULL, party TEXT NOT NULL, category TEXT NOT NULL, time INTEGER NOT NULL, sms_key TEXT UNIQUE)""")
            db.execSQL("""CREATE TABLE categories (party TEXT NOT NULL, direction TEXT NOT NULL,
                category TEXT NOT NULL, PRIMARY KEY (party, direction))""")
            db.execSQL("INSERT INTO entries VALUES (17, 1000, 'EXPENSE', 'Test shop', 'Food', ?, 'kotak:EXPENSE:123456789001')", arrayOf(oldTime))
            db.execSQL("INSERT INTO categories VALUES ('test shop', 'EXPENSE', 'Food')")
            db.version = 1
        }

        Ledger.forDatabase(context, name).use { ledger ->
            ledger.refresh()
            val original = ledger.snapshot.value.transactions.single()
            check(original.id == 17L && original.details.time == oldTime && original.details.paise == 1000L)
            check(original.details.category == Category("Food") && original.details.accountId == null)
            check(original.alerts.single().reference == "123456789001")

            val body = "Rs.10 debited from a/c XX1245 to Test shop via UPI Ref 123456789001"
            val debit = parseAlert(body)
            check(debit.accountSuffix == "1245")
            check(debit.direction == Direction.EXPENSE && debit.counterparty == "Test shop")
            check(KotakParser.parse("JD-KOTAKD-S", body) == debit)
            check(KotakParser.parse("JD-OTHERB-S", body) == null)
            val missingDigits = parseAlert(body.replace("XX1245", "12"))
            check(missingDigits.accountSuffix == null)
            ledger.captureAlert(debit, oldTime + 1)
            check(ledger.snapshot.value.transactions.size == 1)

            ledger.saveAccount(null, "Bank", AccountType.BANK, 50_000, LocalDate.of(2023, 1, 1))
            ledger.saveAccount(null, "Wallet", AccountType.WALLET, null, null)
            val bank = ledger.snapshot.value.accounts.first { it.name == "Bank" }
            val wallet = ledger.snapshot.value.accounts.first { it.name == "Wallet" }

            ledger.captureAlert(debit.copy(reference = "123456789002"), oldTime + 2)
            ledger.captureAlert(debit.copy(reference = "123456789003"), oldTime + 3)
            val pending = ledger.snapshot.value.transactions.first()
            check(pending.needsAccount && !pending.needsCategory)
            ledger.assignAccount(pending.id, bank.id, rememberKotak = true)
            check(ledger.snapshot.value.transactions.filter { it.id != original.id }.all { it.details.accountId == bank.id })
            ledger.categorize(pending.id, Category("Food", "Dining"))
            ledger.save(original.id, original.details.copy(notes = "Migrated record note"))
            val transferDebit = debit.copy(reference = "123456789004")
            ledger.captureAlert(transferDebit, oldTime + 4)
            val learned = ledger.snapshot.value.transactions.first()
            check(learned.details.category == Category("Food", "Dining") && !learned.needsReview)

            ledger.captureAlert(missingDigits.copy(reference = "123456789005"), oldTime + 5)
            val withoutDigits = ledger.snapshot.value.transactions.first()
            check(withoutDigits.needsAccount)
            ledger.assignAccount(withoutDigits.id, bank.id, rememberKotak = false)
            ledger.captureAlert(missingDigits.copy(reference = "123456789006"), oldTime + 6)
            val needsDefault = ledger.snapshot.value.transactions.first()
            check(needsDefault.needsAccount)
            ledger.assignAccount(needsDefault.id, bank.id, rememberKotak = true)
            ledger.captureAlert(missingDigits.copy(reference = "123456789007"), oldTime + 7)
            check(ledger.snapshot.value.transactions.first().details.accountId == bank.id)

            val month = YearMonth.from(localDate(oldTime))
            ledger.makeTransfer(learned.id, bank.id, wallet.id, null)
            val converted = ledger.snapshot.value.transactions.first { it.id == learned.id }
            check(converted.details.direction == Direction.TRANSFER && !converted.needsReview)
            check(converted.alerts.single().key == transferDebit.key())
            checkBalances(ledger, bank, wallet, bankAmount = "440", walletAmount = "10")
            checkCashFlow(ledger, month, income = "0", expenses = "60")

            val credit = parseAlert("Rs.10 credited to your a/c XX6789 from Test shop via UPI Ref 123456789004")
            check(credit.direction == Direction.INCOME && credit.accountSuffix == "6789")
            check(credit.amount == 1000L && credit.counterparty == "Test shop" && credit.reference == transferDebit.reference)
            ledger.captureAlert(credit, oldTime + 8)
            val matching = ledger.snapshot.value.transactions.first()
            check(matching.needsCategory && matching.needsAccount)
            ledger.assignAccount(matching.id, wallet.id, rememberKotak = true)
            val assigned = ledger.snapshot.value.transactions.first { it.id == matching.id }
            check(assigned.needsCategory && !assigned.needsAccount)
            ledger.save(matching.id, assigned.details.copy(notes = "Second alert", tags = listOf("Move")))
            ledger.addReceipt(matching.id, Receipt("test-receipt", "receipt.png"))
            checkCashFlow(ledger, month, income = "10", expenses = "60")
            ledger.makeTransfer(learned.id, bank.id, wallet.id, matching.id)
            val linked = ledger.snapshot.value.transactions.first { it.id == learned.id }
            check(linked.details.direction == Direction.TRANSFER && !linked.needsReview)
            check(linked.details.notes == "Second alert" && linked.details.tags == listOf("Move"))
            check(linked.receipts.single().id == "test-receipt")
            check(linked.alerts.map { it.key }.toSet() == setOf(transferDebit.key(), credit.key()))
            check(ledger.snapshot.value.transactions.none { it.id == matching.id })
            checkBalances(ledger, bank, wallet, bankAmount = "440", walletAmount = "10")
            checkCashFlow(ledger, month, income = "0", expenses = "60")

            val manual = ledger.save(null, EntryDetails(500, Direction.TRANSFER, "", Category(), oldTime + 9, bank.id, wallet.id))
            val entries = ledger.snapshot.value.transactions
            checkBalances(ledger, bank, wallet, bankAmount = "435", walletAmount = "15")
            checkCashFlow(ledger, month, income = "0", expenses = "60")
            ledger.captureAlert(credit, oldTime + 10)
            ledger.captureAlert(transferDebit, oldTime + 11)
            check(ledger.snapshot.value.transactions == entries)
            ledger.delete(linked.id)
            val remaining = ledger.snapshot.value.transactions
            ledger.captureAlert(transferDebit, oldTime + 12)
            ledger.captureAlert(credit, oldTime + 13)
            check(ledger.snapshot.value.transactions == remaining && remaining.any { it.id == manual })
        }

        Ledger.forDatabase(context, name).use { ledger ->
            ledger.refresh()
            val original = ledger.snapshot.value.transactions.first { it.id == 17L }
            check(original.details.time == oldTime && original.details.category == Category("Food"))
            check(original.alerts.single().reference == "123456789001")
            check(original.details.notes == "Migrated record note")
        }
    }

    private fun exerciseReceipt(context: Context, name: String) {
        val source = File.createTempFile("receipt-", ".png", context.cacheDir)
        val files = ReceiptFiles(context)
        val image = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            source.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val receipt = files.copy(Uri.fromFile(source))
            try {
                check(source.delete())
                val preview = checkNotNull(files.preview(receipt.id))
                try {
                    check(preview.width == 2 && preview.height == 2)
                } finally {
                    preview.recycle()
                }

                Ledger.forDatabase(context, name).use { ledger ->
                    ledger.refresh()
                    val entry = ledger.snapshot.value.transactions.first { it.id == 17L }
                    ledger.addReceipt(entry.id, receipt)
                    check(ledger.snapshot.value.transactions.first { it.id == entry.id }.receipts.single() == receipt)
                    ledger.removeReceipt(entry.id, receipt.id)
                    check(ledger.snapshot.value.transactions.first { it.id == entry.id }.receipts.isEmpty())
                }
            } finally {
                files.delete(receipt.id)
            }
            check(files.preview(receipt.id) == null)
        } finally {
            image.recycle()
            source.delete()
        }
    }

    private fun exerciseMessages() {
        fun check(body: String, paise: Long, direction: Direction, party: String, reference: String?, sender: String = "VM-KOTAKB-S") {
            val expected = KotakPayment(paise, direction, party, reference, "1234")
            val actual = KotakParser.parse(sender, body)
            check(actual == expected) { "Expected $expected but got $actual" }
        }
        val ref = "123456789012"
        check("Sent Rs.40.00 from Kotak Bank A/c X1234 to DEMO CAFE on 31-12-26. UPI Ref $ref. Not done by you? Tap demo.in/x",
            4000, Direction.EXPENSE, "DEMO CAFE", ref)
        check("Sent Rs.1,240.50 from Kotak Bank A/c X1234 to Dr. A UPI STORE on 31-12-26. UPI Ref $ref. Not done by you? Tap demo.in/x",
            124050, Direction.EXPENSE, "Dr. A UPI STORE", ref)
        check("Sent Rs.40.00 from Kotak Bank AC X1234 to demo.cafe@invalid on 31-12-26.UPI Ref $ref. Not you, demo.in/x",
            4000, Direction.EXPENSE, "demo.cafe@invalid", ref)
        check("Sent Rs.40.00 from XX1234 to DEMO on 31-Dec-26. UPI ref no. $ref. Not you? Tap demo.in/x to report -Kotak",
            4000, Direction.EXPENSE, "DEMO", ref, "JD-KOTAKD-S")
        check("Received Rs.500.00 in your Kotak Bank AC 1234 from DEMO PERSON on 31-12-26.UPI Ref:$ref",
            50000, Direction.INCOME, "DEMO PERSON", ref)
        check("Received Rs. 500.00 on 31-12-26 in your Kotak Bank A/C x1234 by an A/C linked to mobile x999. IMPS Ref no $ref.",
            50000, Direction.INCOME, "", ref)
        check("Rs. 40.00 is credited to Kotak Bank A/C no. XXXXXX1234 for reversal of UPI transaction Ref no $ref.",
            4000, Direction.INCOME, "", ref)
        val notPayments = listOf(
            "UPI Autopay debit of Rs.99.00 for Demo is scheduled on 31-12-26. Ref 12. Maintain balance in Kotak Bank A/c XX1234.",
            "Your UPI-Mandate is successfully created towards Demo for payment of Rs.99.00. Amount will be debited from Kotak Bank a/c no. XXXXXXXX1234.",
            "Sent Rs.40.00 from Kotak Bank A/c X1234 to DEMO on 31-12-26 failed. UPI Ref $ref.",
        )
        for (body in notPayments) check(KotakParser.parse("VM-KOTAKB-S", body) == null) { "Parsed: $body" }
    }

    private fun exercisePopup(context: Context, name: String) {
        context.deleteDatabase(name)
        val now = 1_700_000_000_000L
        val lunch = KotakPayment(12_000, Direction.EXPENSE, "DEMO CAFE", "223456789001", "1234")
        val ids = Ledger.forDatabase(context, name).use { ledger ->
            check(ledger.bankAccount("Bank") == ledger.bankAccount(" bank "))
            val first = checkNotNull(ledger.capture(lunch, now, lunch.key()))
            check(ledger.capture(lunch, now, lunch.key()) == null)
            val second = lunch.copy(reference = "223456789002", counterparty = "Other shop")
            first to checkNotNull(ledger.capture(second, now + 1, second.key()))
        }
        // A new Ledger starts with nothing in memory, like a process Android has restarted.
        Ledger.forDatabase(context, name).use { ledger ->
            val food = Category("🍜 Food", "Eating out")
            check(!ledger.completePayment(ids.first, "kotak:EXPENSE:000000000000", food, "wrong alert", null))
            val bank = ledger.snapshot.value.accounts.single()
            check(ledger.completePayment(ids.first, lunch.key(), food, "lunch", bank.id))
            val (done, other) = ledger.snapshot.value.transactions.sortedBy { it.details.time }
            check(done.details.category == food && done.details.note == "lunch" && !done.needsReview)
            check(done.details.party == "DEMO CAFE" && done.details.title == "lunch")
            check(other.details.accountId == bank.id && other.needsCategory && other.details.note.isEmpty())

            val repeat = lunch.copy(reference = "223456789003")
            val repeatId = checkNotNull(ledger.capture(repeat, now + 2, repeat.key()))
            val learned = checkNotNull(ledger.findPayment(repeatId, repeat.key()))
            check(learned.details.category == food && !learned.needsReview && learned.details.note.isEmpty())

            val snapshot = ledger.snapshot.value
            fun rank(party: String) = rankCategories(EntryDetails(9_000, Direction.EXPENSE, party, Category(), now + 3),
                snapshot.transactions, snapshot.options)
            check(rank("DEMO CAFE").best == food)
            check(rank("DEMO CAFE").names.containsAll(listOf("🎁 Gift", "Other")))
            check(rankCategories(EntryDetails(9_000, Direction.INCOME, "", Category(), now), snapshot.transactions, snapshot.options).best == null)
            check(ledger.completePayment(repeatId, repeat.key(), Category("Custom", "New"), "", null))
            check(Category("Custom", "New") in ledger.snapshot.value.options.getValue(Direction.EXPENSE))

            ledger.delete(repeatId)
            val reused = lunch.copy(reference = "223456789004")
            check(ledger.capture(reused, now + 4, reused.key()) == repeatId)
            check(!ledger.completePayment(repeatId, repeat.key(), Category("Other"), "stale", null))
            check(ledger.snapshot.value.transactions.first { it.id == repeatId }.details.note.isEmpty())
        }
    }

    private fun exerciseImport(context: Context, name: String) {
        context.deleteDatabase(name)
        val text = """{"format":"m3-import","version":1,"accounts":[
            {"name":"Bank","type":"BANK","openingPaise":100000,"openingDate":"2023-01-01","kotakSuffix":"1234"},
            {"name":"Debt","type":"DEBT"}],"entries":[
            {"key":"a","paise":3000,"direction":"EXPENSE","party":"DEMO FRIEND","category":"👬🏻 Social Life","subcategory":"Games",
             "note":"bowling w demo","time":1700000000000,"account":"Bank","reference":"323456789001","suffix":"1234","alertDirection":"EXPENSE"},
            {"key":"b","paise":5000,"direction":"TRANSFER","note":"demo owes","time":1700000000001,"account":"Bank","destination":"Debt"}]}"""
        Ledger.forDatabase(context, name).use { ledger ->
            check(ledger.importHistory(LedgerImport.parse(text)) == 2)
            check(ledger.importHistory(LedgerImport.parse(text)) == 0)
            val entries = ledger.snapshot.value.transactions
            check(entries.none { it.needsReview })
            val (bank, debt) = ledger.snapshot.value.accounts.sortedBy { it.name }
            check(bank.trackedBalance(entries).compareTo(BigDecimal("920")) == 0)
            check(debt.trackedBalance(entries).compareTo(BigDecimal("50")) == 0)
            val known = KotakPayment(3_000, Direction.EXPENSE, "DEMO FRIEND", "323456789001", "1234")
            check(ledger.capture(known, 1_700_000_000_000L, known.key()) == null)
            val next = known.copy(reference = "323456789002")
            ledger.capture(next, 1_700_000_100_000L, next.key())
            val captured = ledger.snapshot.value.transactions.first()
            check(captured.details.accountId == bank.id && captured.details.category == Category("👬🏻 Social Life", "Games"))
        }
        check(runCatching { LedgerImport.parse("{}") }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun exerciseLaterSchemas(context: Context, name: String) {
        for (version in 2..3) {
            delete(context, name)
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                createVersion2(db)
                if (version == 3) {
                    db.execSQL("ALTER TABLE entries ADD COLUMN note TEXT NOT NULL DEFAULT ''")
                    db.execSQL("ALTER TABLE entries ADD COLUMN import_key TEXT")
                    db.execSQL("CREATE UNIQUE INDEX entry_import_key ON entries(import_key)")
                    db.execSQL("""CREATE TABLE category_options (id INTEGER PRIMARY KEY, direction TEXT NOT NULL,
                        name TEXT NOT NULL COLLATE NOCASE, subcategory TEXT NOT NULL DEFAULT '' COLLATE NOCASE,
                        UNIQUE (direction, name, subcategory))""")
                    db.execSQL("UPDATE entries SET note = 'kept note'")
                }
                db.version = version
            }
            Ledger.forDatabase(context, name).use { ledger ->
                ledger.refresh()
                val entry = ledger.snapshot.value.transactions.single()
                check(entry.id == 5L && entry.details.paise == 2_500L && entry.details.accountId == 1L)
                check(entry.details.category == Category("Food", "Mess") && entry.details.notes == "kept")
                check(entry.details.tags == listOf("tag") && entry.details.note == if (version == 3) "kept note" else "")
                check(entry.alerts.single().let { it.key == "kotak:EXPENSE:423456789001" && it.paise == null })
                check(entry.receipts.single().id == "old-receipt")
                check(ledger.snapshot.value.accounts.single().openingPaise == 9_000L)
                check(ledger.snapshot.value.payeeAccounts.isEmpty())
                val next = KotakPayment(700, Direction.EXPENSE, "Old Shop", "423456789002", "1234")
                ledger.capture(next, 1_700_000_100_000L, next.key())
                val captured = ledger.snapshot.value.transactions.first()
                check(captured.details.accountId == 1L && captured.details.category == Category("Food", "Mess"))
                check(captured.alerts.single().paise == 700L)
            }
        }
    }

    private fun exerciseTransfers(context: Context, name: String) {
        delete(context, name)
        val now = 1_700_000_000_000L
        val month = YearMonth.from(localDate(now))
        val sent = KotakPayment(40_000, Direction.EXPENSE, "DEMO FRIEND", "523456789001", "1234")
        val back = KotakPayment(15_000, Direction.INCOME, "DEMO FRIEND", "523456789002", "1234")
        val saving = KotakPayment(100_000, Direction.EXPENSE, "demo.saver@invalid", "523456789003", "1234")
        Ledger.forDatabase(context, name).use { ledger ->
            val bank = ledger.bankAccount("Bank")
            val sentId = checkNotNull(ledger.capture(sent, now, sent.key()))
            check(ledger.snapshot.value.transactions.single().alerts.single().paise == 40_000L)
            check(!ledger.completeAsTransfer(sentId, back.key(), bank, "Demo Friend", AccountType.DEBT, ""))
            check(ledger.completeAsTransfer(sentId, sent.key(), bank, " Demo Friend ", AccountType.DEBT, "tickets"))
            val friend = ledger.snapshot.value.accounts.first { it.type == AccountType.DEBT }
            val lent = ledger.snapshot.value.transactions.single()
            check(friend.name == "Demo Friend" && lent.details.direction == Direction.TRANSFER)
            check(lent.details.accountId == bank && lent.details.destinationId == friend.id)
            check(lent.details.category == Category() && lent.details.note == "tickets" && !lent.needsReview)
            check(ledger.snapshot.value.payeeAccounts == mapOf("demo friend" to friend.id))
            check(!ledger.completeAsTransfer(sentId, sent.key(), bank, "Demo Friend", AccountType.DEBT, "again"))
            // The suffix was mapped, so later alerts find the bank account.
            val backId = checkNotNull(ledger.capture(back, now + 1, back.key()))
            val returned = checkNotNull(ledger.findPayment(backId, back.key()))
            check(returned.details.accountId == bank && returned.needsCategory)
            check(runCatching {
                ledger.completeAsTransfer(backId, back.key(), bank, "bank", AccountType.DEBT, "")
            }.exceptionOrNull() is IllegalArgumentException)
            check(ledger.completeAsTransfer(backId, back.key(), bank, "demo friend", AccountType.DEBT, ""))
            val repaid = ledger.snapshot.value.transactions.first()
            check(repaid.details.accountId == friend.id && repaid.details.destinationId == bank)

            val savingId = checkNotNull(ledger.capture(saving, now + 2, saving.key()))
            check(ledger.completeAsTransfer(savingId, saving.key(), bank, "Demo Saver", AccountType.SAVINGS, ""))
            val pot = ledger.snapshot.value.accounts.first { it.type == AccountType.SAVINGS }
            val entries = ledger.snapshot.value.transactions
            check(friend.trackedBalance(entries).compareTo(BigDecimal("250")) == 0)
            check(pot.trackedBalance(entries).compareTo(BigDecimal("1000")) == 0)
            val summary = summarize(entries, month)
            check(summary.spent == 0L && summary.received == 0L && summary.categories.isEmpty())
            // Empty days before the first record do not count towards the average.
            val lastDay = month.atEndOfMonth()
            val late = MonthSummary(month, 10_000, 0, emptyList(), emptyList(), lastDay.dayOfMonth)
            check(late.daysTracked(lastDay) == 1 && late.averagePerDay(lastDay) == null)

            // A known friend or savings payee is suggested, never converted by itself.
            val again = sent.copy(reference = "523456789004")
            val againId = checkNotNull(ledger.capture(again, now + 3, again.key()))
            check(checkNotNull(ledger.findPayment(againId, again.key())).needsCategory)
            check(ledger.completePayment(againId, again.key(), Category("Gift"), "", null))
            check("demo friend" !in ledger.snapshot.value.payeeAccounts)
            val third = sent.copy(reference = "523456789005")
            val thirdId = checkNotNull(ledger.capture(third, now + 4, third.key()))
            check(checkNotNull(ledger.findPayment(thirdId, third.key())).details.category == Category("Gift"))
            check(ledger.completeAsTransfer(thirdId, third.key(), bank, "Demo Friend", AccountType.DEBT, ""))
            val fourth = sent.copy(reference = "523456789006")
            val fourthId = checkNotNull(ledger.capture(fourth, now + 5, fourth.key()))
            check(checkNotNull(ledger.findPayment(fourthId, fourth.key())).needsCategory)
            ledger.categorize(fourthId, Category("Food"))
            check("demo friend" !in ledger.snapshot.value.payeeAccounts)
            check("demo.saver@invalid" in ledger.snapshot.value.payeeAccounts)

            check(!ledger.setNote(fourthId, sent.key(), "wrong"))
            check(ledger.setNote(savingId, saving.key(), "rainy day"))
            check(ledger.snapshot.value.transactions.first { it.id == savingId }.details.note == "rainy day")
        }
    }

    private fun exerciseUndo(context: Context, name: String) {
        delete(context, name)
        val now = 1_700_000_000_000L
        val first = KotakPayment(5_000, Direction.EXPENSE, "DEMO STALL", "623456789001", "1234")
        val second = first.copy(reference = "623456789002", counterparty = "OTHER STALL")
        Ledger.forDatabase(context, name).use { ledger ->
            val firstId = checkNotNull(ledger.capture(first, now, first.key()))
            val secondId = checkNotNull(ledger.capture(second, now + 1, second.key()))
            fun entry(id: Long) = ledger.snapshot.value.transactions.first { it.id == id }
            val untouched = entry(firstId)
            val other = entry(secondId)

            // The first payment ever: undo takes back the new account and everything it was given to.
            var bank = ledger.bankAccount("Bank")
            check(ledger.completePayment(firstId, first.key(), Category("Food"), "tea", bank))
            check(ledger.completePayment(firstId, first.key(), Category("Food", "Snacks"), "tea", null))
            check(entry(secondId).details.accountId == bank && ledger.beforeSave(first.key()) == untouched)
            check(!ledger.undoPayment(untouched, second.key()))
            check(ledger.undoPayment(untouched, first.key()))
            check(entry(firstId) == untouched && entry(secondId) == other)
            check(ledger.snapshot.value.accounts.isEmpty())
            check(!ledger.undoPayment(untouched, first.key()))

            bank = ledger.bankAccount("Bank")
            check(ledger.completePayment(firstId, first.key(), Category("Food"), "", bank))
            ledger.forgetUndo(first.key())
            val learned = entry(firstId)

            // A friend payment, then a savings payment into an account that already existed.
            val third = first.copy(reference = "623456789003")
            val thirdId = checkNotNull(ledger.capture(third, now + 2, third.key()))
            val before = entry(thirdId)
            check(before.details.category == Category("Food"))
            check(ledger.completeAsTransfer(thirdId, third.key(), bank, "Demo Pal", AccountType.DEBT, "lent"))
            check(ledger.undoPayment(before, third.key()))
            check(entry(thirdId) == before && entry(firstId) == learned)
            check(ledger.snapshot.value.accounts.single().id == bank && ledger.snapshot.value.payeeAccounts.isEmpty())
            val fourth = first.copy(reference = "623456789004")
            val fourthId = checkNotNull(ledger.capture(fourth, now + 3, fourth.key()))
            check(entry(fourthId).details.category == Category("Food"))

            ledger.saveAccount(null, "Pot", AccountType.SAVINGS, null, null)
            check(ledger.completeAsTransfer(thirdId, third.key(), bank, "Pot", AccountType.SAVINGS, ""))
            check(ledger.undoPayment(before, third.key()))
            check(entry(thirdId) == before && ledger.snapshot.value.accounts.any { it.name == "Pot" })

            // Undoing a category over a friend rule brings the rule back.
            check(ledger.completeAsTransfer(thirdId, third.key(), bank, "Demo Pal", AccountType.DEBT, ""))
            val rule = ledger.snapshot.value.payeeAccounts
            val fifth = first.copy(reference = "623456789005")
            val fifthId = checkNotNull(ledger.capture(fifth, now + 4, fifth.key()))
            val blank = entry(fifthId)
            check(ledger.completePayment(fifthId, fifth.key(), Category("Gift"), "", null))
            check(ledger.snapshot.value.payeeAccounts.isEmpty())
            check(ledger.undoPayment(blank, fifth.key()))
            check(ledger.snapshot.value.payeeAccounts == rule && entry(fifthId) == blank)

            // Once the entry is gone and its row id reused, nothing is undone.
            check(ledger.completePayment(fifthId, fifth.key(), Category("Gift"), "", null))
            ledger.delete(fifthId)
            val sixth = first.copy(reference = "623456789006")
            check(ledger.capture(sixth, now + 5, sixth.key()) == fifthId)
            val reused = entry(fifthId)
            check(!ledger.undoPayment(blank, fifth.key()))
            check(entry(fifthId) == reused)
        }
    }

    /** Made-up wording: the real notifications are not documented. */
    private fun exerciseAppAlerts() {
        fun check(title: String, body: String, paise: Long, direction: Direction, party: String,
            reference: String? = null, suffix: String? = null) {
            val found = AppAlertParser.parse(title, body)
            check(found == KotakPayment(paise, direction, party, reference, suffix)) { "$title | $body gave $found" }
        }
        val out = Direction.EXPENSE
        val into = Direction.INCOME
        check("Demo Pal paid you ₹20.00", "Tap to view", 2_000, into, "Demo Pal")
        check("Demo Pal", "Paid you ₹1,250", 125_000, into, "Demo Pal")
        check("Dr. Demo Pal sent you ₹20", "Lunch", 2_000, into, "Dr. Demo Pal")
        check("Payment successful", "You paid ₹45.50 to Demo Cafe", 4_550, out, "Demo Cafe")
        check("₹45 paid to Demo Cafe", "Tap to view details", 4_500, out, "Demo Cafe")
        check("Payment of ₹45 to Demo Cafe was successful", "", 4_500, out, "Demo Cafe")
        check("Money received", "You have received a payment of Rs. 100 from DEMO PAL.", 10_000, into, "DEMO PAL")
        check("Money sent!", "Rs.100.00 sent from your Kotak811 a/c XX1234 to DEMO PAL via UPI. Ref 123456789001. Avl bal Rs.900.00",
            10_000, out, "DEMO PAL", "123456789001", "1234")
        check("Account debited", "₹100 debited from A/c XX1234 on 31-12-26 to Dr. Demo Pal on 31-12-26. If not you, call us.",
            10_000, out, "Dr. Demo Pal", null, "1234")
        check("Account credited", "Your a/c XX1234 is credited with INR 100 from demo.pal@invalid. UPI Ref No 123456789002",
            10_000, into, "demo.pal@invalid", "123456789002", "1234")
        check("Account update", "Balance: ₹900. ₹100 debited from your account", 10_000, out, "")
        check("Payment sent", "₹100 sent to a/c XX9999 from your a/c XX1234", 10_000, out, "", null, "1234")
        check("Account update", "₹100 debited from your a/c XX1234 and credited to Demo Pal. Avl bal ₹900", 10_000, out, "Demo Pal", null, "1234")
        check("Payment sent", "₹100 paid to Demo Cafe. Not you? Report it in the app", 10_000, out, "Demo Cafe")
        check("Transfer", "Demo Pal transferred ₹100 to your account", 10_000, into, "Demo Pal")
        for ((title, body) in listOf(
            "Payment failed" to "₹45 to Demo Cafe failed",
            "Demo Pal requested ₹45" to "Pay before tomorrow",
            "Get ₹500 cashback" to "When you have paid to a merchant",
            "Bill due" to "₹450 to be paid to Demo Power",
            "Loan of ₹50,000" to "Credited to your account in minutes. Apply now",
            "₹45 to Demo Cafe" to "Your payment is pending",
            "Autopay" to "₹99 will be debited from your account for Demo Music",
            "Use 123456 to log in" to "Never share your OTP. ₹45 paid to Demo Cafe",
            "New feature" to "You can now pay from the app",
            // The first is real, with other amounts. It was once saved as income.
            "Your December report is ready ✅" to "₹50,000 was credited & ₹40,000 was debited from your account.",
            "December wrap" to "₹50,000 was credited & ₹40,000 was debited from your account.",
            "Your monthly summary" to "₹40,000 spent from your account",
            "Spending" to "You spent ₹4,000 from your account this month",
        )) check(AppAlertParser.parse(title, body) == null) { title }
        check(AppAlertParser.mentionsMoney("Payment failed", "₹45 to Demo Cafe failed"))
        check(!AppAlertParser.mentionsMoney("Code", "123456 is the OTP for ₹45"))
        check(!AppAlertParser.mentionsMoney("Hello", "Your statement is ready"))
        check(AlertSource.ofKey("kotak:EXPENSE:1") == AlertSource.SMS && AlertSource.ofKey("app:gpay:id:a:1") == AlertSource.GOOGLE_PAY)
        check(AlertSource.ofPackage("com.example.bank") == null)
    }

    private val Ledger.all get() = snapshot.value.transactions

    private fun exerciseSources(context: Context, name: String) {
        val now = 1_700_000_000_000L
        val minute = 60_000L
        val out = Direction.EXPENSE
        val app = KotakPayment(5_000, out, "Demo Stall", null, null)
        val sms = KotakPayment(5_000, out, "DEMO STALL", "723456789001", "1234")
        fun appKey(slot: String, time: Long, source: AlertSource = AlertSource.KOTAK811, payment: KotakPayment = app) =
            PaymentAlertListener.key(source, payment, slot, payment.toString(), time)
        fun fresh(test: (Ledger) -> Unit) {
            delete(context, name)
            Ledger.forDatabase(context, name).use(test)
        }

        // The app, then the SMS, then Google Pay: one entry, named and sorted by the owner in between.
        fresh { ledger ->
            val key = appKey("a", now)
            val id = checkNotNull(ledger.capture(app.copy(counterparty = ""), now, key))
            val bank = ledger.bankAccount("Bank")
            check(ledger.completePayment(id, key, Category("Food", "Snacks"), "tea", bank))
            check(ledger.capture(sms, now + minute, sms.key()) == null)
            check(ledger.capture(app, now + 2 * minute, appKey("g", now + 2 * minute, AlertSource.GOOGLE_PAY)) == null)
            val entry = ledger.all.single()
            check(entry.alerts.size == 3 && entry.suffix == "1234" && !entry.needsReview)
            check(entry.details.party == "DEMO STALL" && entry.details.note == "tea" && entry.details.time == now)
            check(entry.details.category == Category("Food", "Snacks") && entry.details.accountId == bank)
            // The digits and the payee's category were learned from the late SMS, and undo takes both back.
            val next = sms.copy(reference = "723456789002")
            check(ledger.capture(next, now + 60 * minute, next.key()) != null)
            check(!ledger.all.first().needsReview)
            ledger.delete(ledger.all.first().id)
            check(ledger.undoPayment(checkNotNull(ledger.beforeSave(key)), key))
            val undone = ledger.all.single()
            check(undone.needsCategory && undone.needsAccount && undone.alerts.size == 3 && undone.details.note.isEmpty())
            check(ledger.snapshot.value.accounts.isEmpty())
            val third = sms.copy(reference = "723456789003")
            ledger.capture(third, now + 90 * minute, third.key())
            check(ledger.all.first().needsCategory && ledger.all.first().needsAccount)
        }

        // The SMS first, then the app. A repeat of either changes nothing.
        fresh { ledger ->
            check(ledger.capture(sms, now, sms.key()) != null)
            check(ledger.capture(app, now + minute, appKey("a", now + minute)) == null)
            check(ledger.capture(app, now + minute, appKey("a", now + minute)) == null)
            check(ledger.capture(app, now + 2 * minute, appKey("a", now + 2 * minute)) == null)
            check(ledger.capture(sms, now, sms.key()) == null)
            check(ledger.all.single().alerts.size == 2 && ledger.all.single().details.party == "DEMO STALL")
        }

        // Two equal payments stay two, whatever order the alerts take.
        fresh { ledger ->
            val second = sms.copy(reference = "723456789002")
            check(ledger.capture(app, now, appKey("a", now)) != null)
            check(ledger.capture(app, now + minute, appKey("b", now + minute)) != null)
            check(ledger.capture(sms, now + 1, sms.key()) == null)
            check(ledger.capture(second, now + minute + 1, second.key()) == null)
            check(ledger.all.size == 2 && ledger.all.all { it.alerts.size == 2 })
            val third = sms.copy(reference = "723456789003")
            check(ledger.capture(third, now + minute + 2, third.key()) != null)
        }

        // Equal amounts to different people are matched by name first.
        fresh { ledger ->
            val other = app.copy(counterparty = "Other Person")
            ledger.capture(app, now, appKey("a", now))
            ledger.capture(other, now + minute, appKey("b", now + minute, payment = other))
            val late = sms.copy(counterparty = "OTHER PERSON KUMAR", reference = "723456789002")
            check(ledger.capture(late, now + 2, late.key()) == null)
            check(ledger.capture(sms, now + minute, sms.key()) == null)
            check(ledger.all.all { it.details.party == "Other Person" == it.alerts.any { alert -> alert.reference == late.reference } })
        }

        // Not the same payment: direction, amount, account, bank reference, or too long ago.
        fresh { ledger ->
            val known = app.copy(reference = "723456789009", accountSuffix = "9999")
            ledger.capture(known, now, appKey("a", now, payment = known))
            ledger.capture(app.copy(amount = 7_000), now, appKey("c", now))
            for ((index, different) in listOf(
                sms.copy(accountSuffix = null), sms.copy(reference = "723456789009".reversed(), accountSuffix = "1234"),
                sms.copy(direction = Direction.INCOME), sms.copy(amount = 5_001, reference = "723456789006"),
            ).withIndex()) check(ledger.capture(different, now + 1, different.key()) != null) { "Matched wrongly: $index" }
            val late = sms.copy(amount = 7_000, reference = "723456789005")
            check(ledger.capture(late, now + 16 * minute, late.key()) != null)
            // The bank's reference settles it, even hours later.
            val same = known.copy(counterparty = "DEMO STALL")
            check(ledger.capture(same, now + 300 * minute, same.key()) == null)
        }

        // Deleted or moved to a friend before the second alert: it does not come back, and nothing else is swallowed.
        fresh { ledger ->
            val key = appKey("a", now)
            ledger.delete(checkNotNull(ledger.capture(app, now, key)))
            check(ledger.capture(sms, now + minute, sms.key()) == null && ledger.all.isEmpty())
            val second = sms.copy(reference = "723456789002")
            val id = checkNotNull(ledger.capture(second, now + 2 * minute, second.key()))
            val bank = ledger.bankAccount("Bank")
            check(ledger.completeAsTransfer(id, second.key(), bank, "Demo Pal", AccountType.DEBT, "lent"))
            val moved = ledger.all.single().details
            check(ledger.capture(app, now + 3 * minute, appKey("b", now + 3 * minute)) == null)
            check(ledger.all.single().details == moved && ledger.all.single().alerts.size == 2)
        }

        // With one known bank account an app alert needs no account; digits never seen before ask again.
        fresh { ledger ->
            val id = checkNotNull(ledger.capture(sms, now, sms.key()))
            check(ledger.completePayment(id, sms.key(), Category("Food"), "", ledger.bankAccount("Bank")))
            check(ledger.capture(app, now + 60 * minute, appKey("a", now + 60 * minute)) != null)
            check(!ledger.all.first().needsReview)
            val other = sms.copy(accountSuffix = "5678", reference = "723456789002")
            check(ledger.capture(other, now + 61 * minute, other.key()) == null)
            check(ledger.all.first().needsAccount && ledger.all.first().details.category == Category("Food"))
            ledger.assignAccount(ledger.all.first().id, ledger.bankAccount("Second bank"), rememberKotak = true)
            ledger.capture(app, now + 120 * minute, appKey("b", now + 120 * minute))
            check(ledger.all.first().needsAccount)
        }
    }

    private fun exerciseQuickAdd(context: Context, name: String) {
        val now = 1_700_000_000_000L
        val minute = 60_000L
        val hand = KotakPayment(4_500, Direction.EXPENSE, "", null, null)
        val sms = KotakPayment(4_500, Direction.EXPENSE, "DEMO CAFE", "823456789001", "1234")
        fun key(id: String) = "app:hand:$id"
        for (cash in listOf(false, true)) {
            delete(context, name)
            Ledger.forDatabase(context, name).use { ledger ->
                val own = if (cash) ledger.cashAccount() else ledger.bankAccount("Bank")
                check(!cash || ledger.cashAccount() == own)
                val id = checkNotNull(ledger.capture(hand, now, key("a"), own))
                check(ledger.completePayment(id, key("a"), Category("Food"), "chai", null))
                // Typed twice on purpose means two payments.
                check(ledger.capture(hand, now + 1, key("b"), own) != null)
                // The late SMS belongs to a typed bank payment, but never to cash.
                check((ledger.capture(sms, now + minute, sms.key()) == null) == !cash)
                check(ledger.all.size == if (cash) 3 else 2)
                val typed = ledger.all.first { it.id == id }
                check(typed.details.accountId == own && typed.details.note == "chai" && typed.details.category == Category("Food"))
            }
        }
        // Typed by mistake and deleted: the real payment must still be recorded.
        delete(context, name)
        Ledger.forDatabase(context, name).use { ledger ->
            ledger.delete(checkNotNull(ledger.capture(hand, now, key("a"), ledger.bankAccount("Bank"))))
            check(ledger.capture(sms, now + minute, sms.key()) != null)
        }
        // Paid from M³: either it or the SMS can come first.
        for (smsFirst in listOf(true, false)) {
            delete(context, name)
            Ledger.forDatabase(context, name).use { ledger ->
                val paid = hand.copy(counterparty = "Demo Cafe & Co")
                val alerts = listOf(Triple(sms, now + minute, sms.key()), Triple(paid, now, "app:pay:$now"))
                for ((payment, time, alertKey) in if (smsFirst) alerts else alerts.reversed()) ledger.capture(payment, time, alertKey)
                check(ledger.all.single().alerts.size == 2)
            }
        }
        check(QuickAddWidget.views(context, 46_500).layoutId != 0)
    }

    private fun exercisePayLinks() {
        val open = checkNotNull(UpiLink.parse("upi://pay?pa=demo.cafe@invalid&pn=Demo%20Cafe&mc=5814&cu=INR"))
        check(open.payee == "demo.cafe@invalid" && open.name == "Demo Cafe" && open.paise == null && open.amountGoesAlong)
        check(open.withAmount(4_505).toString() == "upi://pay?pa=demo.cafe@invalid&pn=Demo%20Cafe&mc=5814&cu=INR&am=45.05")
        val empty = checkNotNull(UpiLink.parse("upi://pay?pa=demo@invalid&am=&pn=A%26B"))
        check(empty.name == "A&B" && empty.withAmount(10_000).toString() == "upi://pay?pa=demo@invalid&pn=A%26B&am=100.00&cu=INR")
        check(checkNotNull(UpiLink.parse("upi://pay?pa=demo@invalid&am=0")).withAmount(100).toString() == "upi://pay?pa=demo@invalid&am=1.00&cu=INR")
        // An amount set by the shop, or a signed code, is passed on untouched.
        for (text in listOf("UPI://pay?PA=demo@invalid&am=12.5&tr=X1", "upi://pay?pa=demo@invalid&sign=abc%2B1")) {
            check(checkNotNull(UpiLink.parse(text)).withAmount(9_900).toString() == text)
        }
        check(!checkNotNull(UpiLink.parse("upi://pay?pa=demo@invalid&sign=abc")).amountGoesAlong)
        for (text in listOf("https://pay?pa=demo@invalid", "upi://mandate?pa=demo@invalid", "upi://pay?pn=Demo", "upi://pay?pa=demo", "",
            "upi://pay?pa=demo@invalid&am=-5", "upi://pay?pa=demo@invalid&am=abc", "upi://pay?pa=demo@invalid&cu=USD", "upi:pay")) {
            check(UpiLink.parse(text) == null) { text }
        }

        fun outcome(vararg extras: Pair<String, String>): Pair<UpiOutcome, String?> {
            val answer = UpiOutcome.answer(Intent().apply { for ((name, value) in extras) putExtra(name, value) })
            return UpiOutcome.of(answer) to UpiOutcome.reference(answer)
        }
        check(outcome("response" to "txnId=ABC&responseCode=00&Status=SUCCESS&txnRef=1&ApprovalRefNo=823456789001") ==
            (UpiOutcome.PAID to "823456789001"))
        check(outcome("tezResponse" to """{"Status":"SUCCESS","txnId":"ABC"}""") == (UpiOutcome.PAID to null))
        check(outcome("Status" to "FAILURE").first == UpiOutcome.FAILED)
        check(outcome("Status" to "SUBMITTED").first == UpiOutcome.UNKNOWN && outcome().first == UpiOutcome.UNKNOWN)
        check(UpiOutcome.of(UpiOutcome.answer(null)) == UpiOutcome.UNKNOWN)
    }

    /** Codes drawn into a fake camera frame: off centre, turned, white on black, and none at all. */
    private fun exerciseScanner() {
        val link = "upi://pay?pa=demo@invalid&pn=Demo%20Cafe&mc=5814&tr=ABCDEF123456&cu=INR"
        val code = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 330, 330)
        val width = 1280
        val height = 720
        fun frame(inverted: Boolean, turned: Boolean): ByteArray {
            val (dark, pale) = if (inverted) 215 to 30 else 30 to 215
            val bytes = ByteArray(width * height * 3 / 2) { pale.toByte() }
            for (y in 0 until 330) for (x in 0 until 330) {
                if (if (turned) code[y, 329 - x] else code[x, y]) bytes[(y + 210) * width + x + 640] = dark.toByte()
            }
            return bytes
        }
        for (inverted in listOf(false, true)) for (turned in listOf(false, true)) {
            check(QrReader.read(frame(inverted, turned), width, height) == link) { "inverted $inverted, turned $turned" }
        }
        check(QrReader.read(ByteArray(width * height * 3 / 2) { 90 }, width, height) == null)
        check(QrReader.read(ByteArray(10), width, height) == null)

        // Google Pay must be able to read back exactly the text that was scanned, signature and all.
        for (text in listOf(link, "upi://pay?pa=demo@invalid&pn=Demo Cafe&am=&sign=abc%2B/1==", "upi://pay?pa=demo@invalid&pn=डेमो")) {
            val shared = ScannedCode.share(targetContext, text, "com.example.pay")
            check(shared.`package` == "com.example.pay" && shared.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            val uri = checkNotNull(shared.clipData).getItemAt(0).uri
            val picture = targetContext.contentResolver.openInputStream(uri)!!.use(BitmapFactory::decodeStream)
            val grey = ByteArray(picture.width * picture.height) {
                (picture.getPixel(it % picture.width, it / picture.width) and 0xFF).toByte()
            }
            check(QrReader.read(grey, picture.width, picture.height) == text) { text }
        }
        ScannedCode.forget(targetContext)
        check(!File(targetContext.cacheDir, "codes/code.png").exists())

        fun heard(key: String, direction: Direction = Direction.EXPENSE) = Transaction(1,
            EntryDetails(2_700, direction, "Demo Cafe", Category(), 100), listOf(SmsSource(key, null, null, direction, 100, 2_700)), emptyList())
        check(heard("kotak:EXPENSE:1").isAlertSince(90, null) && heard("app:811:id:a:1").isAlertSince(90, 2_700))
        check(!heard("kotak:EXPENSE:1").isAlertSince(110, null) && !heard("kotak:EXPENSE:1").isAlertSince(90, 2_800))
        check(!heard("app:hand:a").isAlertSince(90, null) && !heard("kotak:INCOME:1", Direction.INCOME).isAlertSince(90, null))
    }

    private fun exerciseBackup(context: Context, name: String) {
        delete(context, name)
        delete(context, "$name-other")
        val now = 1_700_000_000_000L
        val payment = KotakPayment(9_900, Direction.EXPENSE, "=DEMO, \"SHOP\"", "723456789001", "1234")
        Ledger.forDatabase(context, name).use { ledger ->
            val id = checkNotNull(ledger.capture(payment, now, payment.key()))
            check(ledger.receiptFiles.mkdirs())
            val receipt = File(ledger.receiptFiles, "demo-receipt").apply { writeText("picture") }
            ledger.addReceipt(id, Receipt("demo-receipt", "bill.png"))
            val good = ledger.snapshot.value
            val zip = ByteArrayOutputStream().also { Backup.write(context, ledger, it) }.toByteArray()
            val files = unzip(zip)
            check(files.keys == setOf("ledger.db", "receipts/demo-receipt"))

            val csv = Backup.csv(good)
            check(csv.startsWith("\uFEFF\"date\",\"time\""))
            check("\"'=DEMO, \"\"SHOP\"\"\"" in csv && "\"99.00\"" in csv && "\"723456789001\"" in csv)

            fun damage() {
                ledger.delete(id)
                ledger.saveAccount(null, "Later", AccountType.CASH, null, null)
                receipt.delete()
                File(ledger.receiptFiles, "stray").writeText("stray")
            }
            damage()
            Backup.restore(context, ledger, ByteArrayInputStream(zip))
            check(ledger.snapshot.value == good)
            check(receipt.readText() == "picture" && !File(ledger.receiptFiles, "stray").exists())

            val database = files.getValue("ledger.db")
            val newer = changed(context, database) { it.version = Ledger.SCHEMA + 1 }
            val missing = changed(context, database) { it.execSQL("DROP TABLE payee_accounts") }
            val refused = listOf(
                "not a zip".toByteArray(),
                zipOf(mapOf("receipts/demo-receipt" to database)),
                zipOf(files + ("extra.txt" to database)),
                zipOf(files + ("../escape" to database)),
                zipOf(files + ("receipts/../../escape" to database)),
                zipOf(mapOf("ledger.db" to newer)),
                zipOf(mapOf("ledger.db" to missing)),
                zipOf(mapOf("ledger.db" to "not a database".repeat(100).toByteArray())),
                zipOf(mapOf("ledger.db" to database.copyOf(database.size / 2))),
            )
            val kept = ledger.snapshot.value
            for ((index, bytes) in refused.withIndex()) {
                val failure = runCatching { Backup.restore(context, ledger, ByteArrayInputStream(bytes)) }.exceptionOrNull()
                check(failure is IllegalArgumentException) { "Bad backup $index: $failure" }
                ledger.refresh()
                check(ledger.snapshot.value == kept && receipt.readText() == "picture") { "Bad backup $index changed data" }
            }
        }

        // The process dies after the current files were moved aside and before the restore finished.
        val live = context.getDatabasePath(name)
        val receipts = File(live.path + "-receipts")
        val kept = Ledger.forDatabase(context, name).use { it.refresh(); it.snapshot.value }
        check(live.renameTo(File(live.path + ".old")))
        check(receipts.renameTo(File(receipts.path + ".old")))
        live.writeText("half restored")
        File(live.path + ".restoring").createNewFile()
        Ledger.forDatabase(context, name).use { ledger ->
            ledger.refresh()
            check(ledger.snapshot.value == kept)
            check(File(receipts, "demo-receipt").readText() == "picture" && !File(live.path + ".restoring").exists())
        }
    }

    private fun exerciseBackupFiles() {
        val older = (1..9).map { "m3-backup-2027-01-0$it.zip" }
        val others = older + "m3-backup-2027-01-10 (1).zip" + "notes.zip" + "m3-backup-2020-01-01.zip.bak"
        check(Backup.outdated(others, "m3-backup-2027-01-10.zip") ==
            setOf("m3-backup-2027-01-10 (1).zip", older[0], older[1]))
        check(Backup.outdated(listOf("holiday.zip"), "m3-backup-2027-01-10.zip").isEmpty())
        val day = 86_400_000L
        check(Backup.isDue(0, 100 * day) && Backup.isDue(93 * day, 100 * day) && !Backup.isDue(94 * day, 100 * day))
    }

    private fun parseAlert(body: String): KotakPayment = checkNotNull(KotakParser.parse("VM-KOTAKB", body))

    private fun KotakPayment.key(): String = "kotak:${direction.name}:${checkNotNull(reference)}"

    private fun Ledger.captureAlert(payment: KotakPayment, time: Long) = capture(payment, time, payment.key())

    private fun checkBalances(ledger: Ledger, bank: Account, wallet: Account, bankAmount: String, walletAmount: String) {
        val entries = ledger.snapshot.value.transactions
        check(bank.trackedBalance(entries).compareTo(BigDecimal(bankAmount)) == 0)
        check(wallet.trackedBalance(entries).compareTo(BigDecimal(walletAmount)) == 0)
    }

    private fun checkCashFlow(ledger: Ledger, month: YearMonth, income: String, expenses: String) {
        val summary = summarize(ledger.snapshot.value.transactions, month)
        check(summary.received == BigDecimal(income).movePointRight(2).longValueExact())
        check(summary.spent == BigDecimal(expenses).movePointRight(2).longValueExact())
    }
}

internal fun createVersion2(db: SQLiteDatabase) {
    listOf(
        """CREATE TABLE accounts (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, type TEXT NOT NULL,
            opening_paise INTEGER, opening_date TEXT, archived INTEGER NOT NULL DEFAULT 0)""",
        """CREATE TABLE entries (id INTEGER PRIMARY KEY, paise INTEGER NOT NULL, direction TEXT NOT NULL,
            party TEXT NOT NULL, category TEXT NOT NULL, time INTEGER NOT NULL, sms_key TEXT UNIQUE,
            account_id INTEGER REFERENCES accounts(id), destination_id INTEGER REFERENCES accounts(id),
            subcategory TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '', tags TEXT NOT NULL DEFAULT '[]')""",
        """CREATE TABLE categories (party TEXT NOT NULL, direction TEXT NOT NULL, category TEXT NOT NULL,
            subcategory TEXT NOT NULL DEFAULT '', PRIMARY KEY (party, direction))""",
        """CREATE TABLE sms_sources (sms_key TEXT PRIMARY KEY,
            entry_id INTEGER REFERENCES entries(id) ON DELETE SET NULL,
            reference TEXT, suffix TEXT, direction TEXT NOT NULL, received_at INTEGER NOT NULL)""",
        """CREATE TABLE kotak_accounts (suffix TEXT PRIMARY KEY, account_id INTEGER NOT NULL REFERENCES accounts(id))""",
        """CREATE TABLE receipts (id TEXT PRIMARY KEY,
            entry_id INTEGER NOT NULL REFERENCES entries(id) ON DELETE CASCADE, name TEXT NOT NULL)""",
        "INSERT INTO accounts VALUES (1, 'Bank', 'BANK', 9000, '2023-01-01', 0)",
        """INSERT INTO entries VALUES (5, 2500, 'EXPENSE', 'Old Shop', 'Food', 1700000000000, NULL, 1, NULL,
            'Mess', 'kept', '["tag"]')""",
        "INSERT INTO categories VALUES ('old shop', 'EXPENSE', 'Food', 'Mess')",
        """INSERT INTO sms_sources VALUES ('kotak:EXPENSE:423456789001', 5, '423456789001', '1234', 'EXPENSE',
            1700000000000)""",
        "INSERT INTO kotak_accounts VALUES ('1234', 1)",
        "INSERT INTO receipts VALUES ('old-receipt', 5, 'bill.png')",
    ).forEach(db::execSQL)
}

internal fun unzip(bytes: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
    generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
}

internal fun zipOf(files: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { output ->
    ZipOutputStream(output).use { zip ->
        for ((name, bytes) in files) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
}.toByteArray()

internal fun changed(context: Context, database: ByteArray, change: (SQLiteDatabase) -> Unit): ByteArray {
    val file = File.createTempFile("backup-", ".db", context.cacheDir)
    try {
        file.writeBytes(database)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(change)
        return file.readBytes()
    } finally {
        file.delete()
    }
}

/** Test databases only, with the receipt folder that belongs to each. */
internal fun delete(context: Context, name: String) {
    context.deleteDatabase(name)
    val path = context.getDatabasePath(name).path
    for (suffix in listOf("-receipts", "-receipts.old", ".old", ".restoring")) File(path + suffix).deleteRecursively()
}
