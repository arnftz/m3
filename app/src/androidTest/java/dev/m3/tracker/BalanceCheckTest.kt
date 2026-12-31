package dev.m3.tracker

import android.content.Context
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

private fun at(day: Int, hour: Int = 12): Long =
    LocalDate.of(2025, 4, day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

internal fun exerciseBalanceCheck(context: Context, name: String) {
    exerciseComparing(context, name)
    exerciseFirstCheck(context, name)
    check(parseBalance("0") == 0L && parseBalance("-1,200.5") == -1_20_050L && parseBalance("1.234") == null)
    check(balanceFromTyped(AccountType.CARD, "120") == -12_000L && balanceFromTyped(AccountType.BANK, "120") == 12_000L)
    check(differenceText(AccountType.BANK, BigDecimal("120.00")) == "M³ has ₹120 more than your bank")
    check(differenceText(AccountType.CASH, BigDecimal.ZERO) == "Matches what you counted")
    check(checkedAgo(at(1), LocalDate.of(2025, 4, 4)) == "checked 3 days ago")
    delete(context, name)
}

private fun Ledger.account(name: String): Account = snapshot.value.accounts.first { it.name == name }

private fun Ledger.result(name: String): CheckResult =
    checkNotNull(latestCheck(account(name), snapshot.value.checks, snapshot.value.transactions))

private fun Ledger.add(
    paise: Long, direction: Direction, time: Long, account: String, to: String? = null, party: String = "Demo Cafe",
): Long = save(null, EntryDetails(paise, direction, party, Category(), time, account(account).id, to?.let { account(it).id }))

private fun CheckResult.differs(rupees: String) = difference.compareTo(BigDecimal(rupees)) == 0

private fun exerciseComparing(context: Context, name: String) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        val opened = LocalDate.of(2025, 4, 1)
        ledger.saveAccount(null, "Bank", AccountType.BANK, 100_000, opened)
        ledger.saveAccount(null, "Cash", AccountType.CASH, 0, opened)
        ledger.saveAccount(null, "Card", AccountType.CARD, 0, opened)
        val bank = ledger.account("Bank").id
        fun expense(paise: Long, time: Long) = ledger.add(paise, Direction.EXPENSE, time, "Bank")

        expense(10_000, at(2))
        ledger.checkBalance(bank, 90_000, at(3))
        check(ledger.result("Bank").matches && ledger.result("Bank").suspect == null)
        // A payment after the check changes nothing.
        expense(5_000, at(4))
        check(ledger.result("Bank").matches)

        // M³ has more: a payment is missing. It was last right on the 3rd.
        ledger.checkBalance(bank, 73_000, at(6))
        check(ledger.result("Bank").let { it.differs("120") && it.since == at(3) && it.suspect == null })
        // Adding it with its earlier date clears the difference.
        val found = expense(12_000, at(5))
        check(ledger.result("Bank").matches)

        // M³ has less.
        ledger.checkBalance(bank, 80_000, at(7))
        check(ledger.result("Bank").let { it.differs("-70") && it.since == at(6) })

        // The only entry since the last match explains the difference: it may be there twice.
        ledger.checkBalance(bank, 73_000, at(8))
        check(ledger.result("Bank").matches)
        val suspect = expense(2_000, at(9))
        ledger.checkBalance(bank, 73_000, at(10))
        check(ledger.result("Bank").let { it.differs("-20") && it.since == at(8) && it.suspect?.id == suspect })
        // With two that would explain it, neither is named.
        expense(2_000, at(9, 13))
        ledger.checkBalance(bank, 71_000, at(11))
        check(ledger.result("Bank").let { it.differs("-20") && it.since == at(8) && it.suspect == null })
        check(ledger.snapshot.value.transactions.any { it.id == found })

        // Transfers move both balances.
        ledger.add(10_000, Direction.TRANSFER, at(20), "Bank", "Cash")
        ledger.checkBalance(ledger.account("Cash").id, 10_000, at(21))
        check(ledger.result("Cash").matches)
        ledger.add(3_000, Direction.TRANSFER, at(22), "Bank", "Cash")
        ledger.checkBalance(ledger.account("Cash").id, 10_000, at(23))
        check(ledger.result("Cash").let { it.differs("30") && it.suspect != null })

        // What is owed on a card is a negative balance.
        ledger.add(12_000, Direction.EXPENSE, at(2), "Card")
        ledger.checkBalance(ledger.account("Card").id, checkNotNull(balanceFromTyped(AccountType.CARD, "240")), at(3))
        check(ledger.result("Card").let { it.differs("120") && it.suspect == null })

        // An adjustment clears it, adds one entry and teaches no rule.
        val count = ledger.snapshot.value.transactions.size
        val accounts = ledger.snapshot.value.accounts
        val checks = ledger.snapshot.value.checks
        ledger.adjustBalance(ledger.result("Card").check.id)
        check(ledger.result("Card").matches && ledger.snapshot.value.transactions.size == count + 1)
        val added = ledger.snapshot.value.transactions.single { it.details.note == "Balance adjustment" }.details
        check(added.direction == Direction.EXPENSE && added.paise == 12_000L && added.time == at(3) && added.party == "")
        check(added.category == Category("Other", "Adjustment"))
        check(ledger.snapshot.value.accounts == accounts && ledger.snapshot.value.checks == checks)
        ledger.adjustBalance(ledger.result("Card").check.id)
        check(ledger.snapshot.value.transactions.size == count + 1)
        ledger.checkBalance(ledger.account("Card").id, -20_000, at(4))
        ledger.adjustBalance(ledger.result("Card").check.id)
        check(ledger.result("Card").matches)
        check(ledger.snapshot.value.transactions.any {
            it.details.direction == Direction.INCOME && it.details.category == Category("Other") && it.details.paise == 4_000L
        })
        ledger.readableDatabase.rawQuery("SELECT count(*) FROM categories", null).use {
            check(it.moveToFirst() && it.getInt(0) == 0)
        }

        val kept = ledger.snapshot.value.checks
        ledger.refresh()
        check(ledger.snapshot.value.checks == kept)
    }
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.refresh()
        check(ledger.result("Card").matches && ledger.snapshot.value.checks.size == 10)
    }
}

private fun exerciseFirstCheck(context: Context, name: String) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Bank", AccountType.BANK, null, null)
        ledger.saveAccount(null, "Wallet", AccountType.WALLET, null, null)
        ledger.add(9_000, Direction.EXPENSE, at(4), "Bank")
        ledger.add(3_000, Direction.EXPENSE, at(5, 9), "Bank")
        ledger.add(1_000, Direction.INCOME, at(5, 10), "Bank")
        ledger.add(500, Direction.TRANSFER, at(5, 11), "Bank", "Wallet")
        ledger.add(2_000, Direction.EXPENSE, at(5, 15), "Bank")
        ledger.checkBalance(ledger.account("Bank").id, 50_000, at(5, 12))
        val bank = ledger.account("Bank")
        check(bank.openingPaise == 52_500L && bank.openingDate == LocalDate.of(2025, 4, 5))
        check(ledger.result("Bank").matches)
        check(bank.trackedBalance(ledger.snapshot.value.transactions).compareTo(BigDecimal("480")) == 0)
        // Zero is a balance too.
        ledger.checkBalance(ledger.account("Wallet").id, 0, at(5, 12))
        check(ledger.result("Wallet").matches && ledger.account("Wallet").openingPaise == -500L)
    }
}
