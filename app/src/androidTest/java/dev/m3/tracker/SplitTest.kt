package dev.m3.tracker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

private val splitDay: LocalDate = LocalDate.of(2025, 4, 10)
private val splitTime = splitDay.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
private const val SPLIT_MINUTE = 60_000L
private const val SPLIT_KEY = "kotak:EXPENSE:623456789001"
private val splitSms = KotakPayment(100_001, Direction.EXPENSE, "DEMO MART", "623456789001", "1234")
private val food = Category("Food")
private val home = Category("Demo Home")

private fun refused(action: () -> Unit) {
    check(runCatching(action).exceptionOrNull() is IllegalArgumentException)
}

private fun splitLedger(context: Context, name: String, test: (Ledger, Long, Long) -> Unit) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Bank", AccountType.BANK, 50_00_000, LocalDate.of(2025, 1, 1))
        val bank = ledger.snapshot.value.accounts.single().id
        val id = checkNotNull(ledger.capture(splitSms, splitTime, SPLIT_KEY, bank))
        test(ledger, bank, id)
    }
}

private val Ledger.entries get() = snapshot.value.transactions
private fun Ledger.entry(id: Long) = entries.first { it.id == id }
private fun Ledger.named(name: String) = snapshot.value.accounts.first { it.name == name }
private fun Ledger.balance(name: String) = named(name).trackedBalance(entries)

/** Changes the database behind the ledger's back, then reloads it. */
private fun direct(context: Context, name: String, ledger: Ledger, sql: String) {
    SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
        .use { it.execSQL(sql) }
    ledger.refresh()
}

private fun laterAlert(ledger: Ledger) {
    val app = KotakPayment(100_001, Direction.EXPENSE, "Demo Mart", null, null)
    val time = splitTime + 2 * SPLIT_MINUTE
    val key = PaymentAlertListener.key(AlertSource.KOTAK811, app, "split", app.toString(), time)
    val before = ledger.entries.size
    check(ledger.capture(app, time, key) == null)
    check(ledger.entries.size == before && ledger.entries.sumOf { it.details.paise } == 100_001L)
}

internal fun exerciseSplits(context: Context, name: String) {
    check(equalShares(100_001, 3) == listOf(33_335L, 33_333L, 33_333L))
    check(splitRemainder(1_000, listOf("4", "", "99")) == 600L && splitRemainder(1_000, listOf("11", "")) == -100L)
    exerciseLines(context, name)
    exerciseSplitTotals(context, name)
    exerciseSplitGuards(context, name)
    delete(context, name)
}

/** In lists, friends' parts go on the bill's row, and money from a friend reads as coming in. */
private fun exerciseLines(context: Context, name: String) = splitLedger(context, name) { ledger, bank, id ->
    ledger.split(id, listOf(SplitPart(40_001, food), SplitPart(30_000, friend = "Ravi"), SplitPart(30_000, friend = "Ritu")))
    val ravi = ledger.named("Ravi").id
    val back = ledger.save(null, EntryDetails(30_000, Direction.TRANSFER, "RAVI", Category(), splitTime + SPLIT_MINUTE, ravi, bank))
    val accounts = ledger.snapshot.value.accounts
    val lines = paymentLines(ledger.entries)
    check(lines.map { it.entry.id } == listOf(back, id) && lines.sumOf { it.entry.spent } == 40_001L)
    check(lines.last().forFriends.size == 2 && !lines.last().otherParts)
    check(lineDetail(lines.last(), accounts) == "${inr(60_000)} for 2 friends")
    check(lineDetail(lines.first(), accounts) == "From Ravi" && checkNotNull(sideMove(lines.first().entry.details, accounts)).incoming)

    // Without the bill in the list, each part is a row of its own.
    val parts = ledger.entries.filter { it.splitOf == id }
    check(paymentLines(parts).map { it.entry } == parts)
    check(parts.map { lineDetail(PaymentLine(it), accounts) }.toSet() == setOf("To Ravi", "To Ritu"))

    // Parts in the owner's other categories stay rows, and one friend is named.
    ledger.split(id, listOf(SplitPart(1, food), SplitPart(40_000, home), SplitPart(60_000, friend = "Ravi")))
    val mixed = paymentLines(ledger.entries)
    check(mixed.size == 3 && mixed.single { it.entry.id == id }.let { it.otherParts && it.forFriends.size == 1 })
    check(lineDetail(mixed.single { it.entry.id == id }, accounts) == "${inr(60_000)} for Ravi")

    // A move between the owner's own accounts is neither in nor out.
    ledger.saveAccount(null, "Cash", AccountType.CASH, null, null)
    val own = EntryDetails(5, Direction.TRANSFER, "", Category(), splitTime, bank, ledger.named("Cash").id)
    check(sideMove(own, ledger.snapshot.value.accounts) == null)

    val names = listOf("Ravi", "Ritu", "Kabir", "Demo Friend")
    check(names.map { initials(it, names) } == listOf("Ra", "Ri", "K", "DF"))
    check(initials("ravi", listOf("Ravi")) == "R" && initials("😀x", emptyList()) == "😀")
}

private fun exerciseSplitTotals(context: Context, name: String) = splitLedger(context, name) { ledger, _, id ->
    val before = ledger.balance("Bank")
    val month = YearMonth.from(splitDay)
    refused { ledger.split(id, listOf(SplitPart(100_001, food))) }
    refused { ledger.split(id, listOf(SplitPart(1, food), SplitPart(2, home))) }
    refused { ledger.split(id, listOf(SplitPart(1, friend = "Asha"), SplitPart(100_000, friend = "Ravi"))) }
    refused { ledger.split(id, listOf(SplitPart(1, food), SplitPart(100_000, friend = "bank"))) }
    check(ledger.entries.size == 1 && ledger.snapshot.value.accounts.size == 1)

    // A friend listed first moves behind the category part, which keeps the alert.
    ledger.split(id, listOf(SplitPart(33_335, friend = "Asha"), SplitPart(33_333, food), SplitPart(33_333, home)))
    var group = splitGroup(ledger.entry(id), ledger.entries)
    check(group.size == 3 && group.first().id == id && group.first().details.category == food)
    check(group.first().alerts.single().paise == 100_001L && group.drop(1).all { it.splitOf == id && it.alerts.isEmpty() })
    check(group.all { it.details.party == "DEMO MART" && it.details.time == splitTime && it.isSplit(ledger.entries) })
    check(ledger.balance("Bank").compareTo(before) == 0)
    check(ledger.named("Asha").type == AccountType.DEBT && ledger.balance("Asha").compareTo(BigDecimal("333.35")) == 0)
    check(summarize(ledger.entries, month).spent == 66_666L)
    check(summarize(ledger.entries, month).categories.associate { it.name to it.paise } ==
        mapOf("Food" to 33_333L, "Demo Home" to 33_333L))
    check(home in ledger.snapshot.value.options.getValue(Direction.EXPENSE))

    check(ledger.capture(splitSms, splitTime, SPLIT_KEY) == null && ledger.entries.size == 3)
    laterAlert(ledger)

    // Editing from another part replaces the group, finds the friend ignoring case and keeps its receipts.
    ledger.archive(ledger.named("Asha").id, true)
    val child = ledger.entries.first { it.splitOf == id }.id
    ledger.addReceipt(child, Receipt("split-receipt", "Bill"))
    ledger.split(child, listOf(SplitPart(60_001, food, note = "Dinner"), SplitPart(40_000, friend = "asha")))
    group = splitGroup(ledger.entry(id), ledger.entries)
    check(ledger.entries.size == 2 && group.map { it.details.paise } == listOf(60_001L, 40_000L))
    check(group.first().details.note == "Dinner" && group.first().receipts.single().id == "split-receipt")
    check(!ledger.named("Asha").archived && ledger.snapshot.value.accounts.size == 2)
    check(ledger.balance("Bank").compareTo(before) == 0 && ledger.balance("Asha").compareTo(BigDecimal("400")) == 0)

    ledger.unsplit(group.last().id)
    check(ledger.entries.single().let { it.id == id && it.details.paise == 100_001L && it.details.category == food })
    check(!ledger.entry(id).isSplit(ledger.entries) && ledger.entry(id).receipts.size == 1)
    check(ledger.balance("Bank").compareTo(before) == 0 && ledger.balance("Asha").signum() == 0)
    refused { ledger.unsplit(id) }

    // No split teaches a payee rule.
    check(ledger.snapshot.value.payeeAccounts.isEmpty())
    val next = splitSms.copy(reference = "623456789002")
    val second = checkNotNull(ledger.capture(next, splitTime + 60 * SPLIT_MINUTE, "kotak:EXPENSE:623456789002"))
    check(ledger.entry(second).needsCategory)

    // Deleting a part deletes the whole payment and returns every receipt.
    ledger.split(id, listOf(SplitPart(1, food), SplitPart(100_000, home)))
    val other = ledger.entries.first { it.splitOf == id }.id
    ledger.addReceipt(other, Receipt("second-receipt", "Slip"))
    check(ledger.delete(other).map { it.id }.toSet() == setOf("split-receipt", "second-receipt"))
    check(ledger.entries.single().id == second)
    check(ledger.capture(splitSms, splitTime, SPLIT_KEY) == null && ledger.entries.size == 1)
}

private fun exerciseSplitGuards(context: Context, name: String) {
    // An alert from before amounts were kept, with no payee yet, split right after the popup saved it.
    splitLedger(context, name) { ledger, bank, id ->
        direct(context, name, ledger, "UPDATE sms_sources SET paise = NULL")
        direct(context, name, ledger, "UPDATE entries SET party = ''")
        check(ledger.completePayment(id, SPLIT_KEY, food, "", null))
        val saved = ledger.entry(id)
        ledger.split(id, listOf(SplitPart(1, food), SplitPart(100_000, friend = "Asha")))
        check(!ledger.undoPayment(saved, SPLIT_KEY))
        check(!ledger.completePayment(id, SPLIT_KEY, home, "", null))
        check(!ledger.completeAsTransfer(id, SPLIT_KEY, bank, "Ravi", AccountType.DEBT, ""))
        check(ledger.entries.size == 2 && ledger.entry(id).alerts.single().paise == 100_001L)
        laterAlert(ledger)
        check(ledger.entries.all { it.details.party == "Demo Mart" && it.details.accountId == bank })

        val child = ledger.entries.first { it.splitOf == id }
        ledger.saveAccount(null, "Cash", AccountType.CASH, null, null)
        val cash = ledger.named("Cash").id
        for (member in listOf(ledger.entry(id), child)) {
            refused { ledger.save(member.id, member.details.copy(paise = 5)) }
            refused { ledger.assignAccount(member.id, cash, false) }
            refused { ledger.makeTransfer(member.id, bank, cash, null) }
        }
        refused { ledger.save(id, ledger.entry(id).details.copy(accountId = cash)) }
        refused { ledger.save(child.id, child.details.copy(destinationId = cash)) }
        check(matchingAlerts(ledger.entry(id).copy(id = -1), ledger.entries).isEmpty())
        ledger.categorize(id, home)
        check(ledger.entry(id).details.category == home)

        val later = splitTime + 24 * 60 * SPLIT_MINUTE
        ledger.save(child.id, child.details.copy(time = later, note = "Share"))
        check(ledger.entries.all { it.details.time == later } && ledger.entry(child.id).details.note == "Share")
    }
    // A refunded part fixes the split as it is.
    splitLedger(context, name) { ledger, bank, id ->
        ledger.split(id, listOf(SplitPart(50_000, food), SplitPart(50_001, home)))
        val refund = ledger.save(null,
            EntryDetails(100, Direction.INCOME, "DEMO MART", Category(), splitTime + SPLIT_MINUTE, bank))
        direct(context, name, ledger, "UPDATE entries SET refund_of = $id WHERE id = $refund")
        check(ledger.entry(id).refunded == 100L)
        refused { ledger.split(id, listOf(SplitPart(1, food), SplitPart(100_000, home))) }
        refused { ledger.unsplit(id) }
        check(splitGroup(ledger.entry(id), ledger.entries).size == 2)
    }
}
