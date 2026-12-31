package dev.m3.tracker

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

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
        }
        targetContext.deleteDatabase(name)
        val report = result.fold(
            { "Ledger migration, capture, account rules, transfers, cash flow and receipts passed.\n" },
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

    private fun parseAlert(body: String): KotakPayment = checkNotNull(KotakParser.parse("VM-KOTAKB", body))

    private fun KotakPayment.key(): String = "kotak:${direction.name}:${checkNotNull(reference)}"

    private fun Ledger.captureAlert(payment: KotakPayment, time: Long) = capture(payment, time, payment.key())

    private fun checkBalances(ledger: Ledger, bank: Account, wallet: Account, bankAmount: String, walletAmount: String) {
        val entries = ledger.snapshot.value.transactions
        check(bank.trackedBalance(entries).compareTo(BigDecimal(bankAmount)) == 0)
        check(wallet.trackedBalance(entries).compareTo(BigDecimal(walletAmount)) == 0)
    }

    private fun checkCashFlow(ledger: Ledger, month: YearMonth, income: String, expenses: String) {
        val cashFlow = monthlyCashFlow(ledger.snapshot.value.transactions, month)
        check(cashFlow.income.compareTo(BigDecimal(income)) == 0)
        check(cashFlow.expenses.compareTo(BigDecimal(expenses)) == 0)
    }
}
