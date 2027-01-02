package dev.m3.tracker

import android.content.Context
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun exerciseRefundLinks(context: Context, name: String) {
    exerciseRefundCandidates()
    exerciseRefundLinking(context, name)
    exerciseRefundDirections(context, name)
    delete(context, name)
}

private fun noon(date: LocalDate): Long = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

private fun alertKey(payment: KotakPayment) = "kotak:${payment.direction.name}:${payment.reference}"

private fun refused(work: () -> Unit) = check(runCatching(work).exceptionOrNull() is IllegalArgumentException)

private fun exerciseRefundCandidates() {
    val day = LocalDate.of(2025, 8, 1)
    fun entry(id: Long, paise: Long, party: String, date: LocalDate, direction: Direction = Direction.EXPENSE) =
        Transaction(id, EntryDetails(paise, direction, party, Category(), noon(date)), emptyList(), emptyList())
    val income = entry(1, 30_000, "Demo Shop", day, Direction.INCOME)
    val purchases = listOf(
        entry(2, 100_000, "demo shop", day.minusDays(100)),
        entry(3, 30_000, "Other", day.minusDays(90)),
        entry(4, 50_000, "Other", day.minusDays(20)),
        entry(5, 10_000, "Other", day.minusDays(1)),
        entry(6, 30_000, "Demo Shop", day.minusDays(181)),
        entry(7, 20_000, "Demo Shop", day.minusDays(180)),
        entry(8, 30_000, "Demo Shop", day.plusDays(1)),
        entry(9, 30_000, "Demo Shop", day.minusDays(150)),
        entry(10, 30_000, "Demo Shop", day.minusDays(2)).copy(refunded = 30_000),
    )
    check(refundCandidates(income, purchases + income).map { it.id } == listOf(9L, 2L, 7L, 3L, 4L, 5L))
    check(refundSuggestion(income, purchases)?.id == 9L)
    // Only what is left counts, and a different amount is not suggested.
    check(refundSuggestion(income, listOf(purchases[0])) == null)
    check(refundSuggestion(income, listOf(purchases[0].copy(refunded = 70_000)))?.id == 2L)
    check(refundSuggestion(income, listOf(purchases[1])) == null)
    val unnamed = entry(11, 30_000, "", day, Direction.INCOME)
    val blank = listOf(entry(12, 50_000, "", day.minusDays(5)), entry(13, 30_000, "Other", day.minusDays(9)))
    check(refundCandidates(unnamed, blank).map { it.id } == listOf(13L, 12L))
    check(refundSuggestion(unnamed, blank) == null)
}

private fun exerciseRefundLinking(context: Context, name: String) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Bank", AccountType.BANK, 10_00_000, LocalDate.of(2025, 1, 1))
        val bank = ledger.snapshot.value.accounts.single()
        fun add(paise: Long, direction: Direction, date: LocalDate, category: String = ""): Long = ledger.save(null,
            EntryDetails(paise, direction, "Demo Shop", Category(category), noon(date), bank.id))
        fun all() = ledger.snapshot.value.transactions
        fun entry(id: Long) = all().first { it.id == id }
        fun pending() = all().count { it.needsReview }

        val shoes = add(100_000, Direction.EXPENSE, LocalDate.of(2025, 1, 10), "Clothes")
        val first = add(40_000, Direction.INCOME, LocalDate.of(2025, 2, 5))
        val second = add(90_000, Direction.INCOME, LocalDate.of(2025, 2, 6))
        val balance = bank.trackedBalance(all())
        val payees = ledger.snapshot.value.payeeAccounts
        check(pending() == 2)

        refused { ledger.linkRefund(shoes, first) }
        refused { ledger.linkRefund(shoes, null) }
        refused { ledger.linkRefund(first, second) }
        refused { ledger.linkRefund(first, first) }
        check(all().all { it.refundOf == null })

        ledger.linkRefund(first, shoes)
        check(pending() == 1 && entry(shoes).refunded == 40_000L && entry(first).received == 0L)
        check(summarize(all(), YearMonth.of(2025, 1)).spent == 60_000L)
        ledger.linkRefund(second, shoes)
        check(pending() == 0 && entry(shoes).spent == 0L && entry(second).received == 30_000L)
        check(bank.trackedBalance(all()).compareTo(balance) == 0 && ledger.snapshot.value.payeeAccounts == payees)

        val rows = Backup.csv(ledger.snapshot.value).trimEnd().split("\r\n")
        check(rows.first().endsWith("\"reference\",\"refund for\",\"group\""))
        check(rows.count { it.endsWith("\"Demo Shop, 2025-01-10\",\"\"") } == 2)
        check(rows.single { "\"1000.00\"" in it }.endsWith(",\"\""))

        ledger.linkRefund(first, null)
        check(entry(first).refundOf == null && entry(first).needsCategory && entry(shoes).refunded == 90_000L)

        // No rule was learned from the refunds, so the next income from this payee still asks.
        val later = KotakPayment(5_000, Direction.INCOME, "Demo Shop", "523456789001", null)
        val captured = checkNotNull(ledger.capture(later, noon(LocalDate.of(2025, 3, 1)), alertKey(later), bank.id))
        check(entry(captured).needsCategory)

        ledger.delete(second)
        check(entry(shoes).refunded == 0L)
        ledger.linkRefund(first, shoes)
        ledger.delete(shoes)
        check(entry(first).refundOf == null && entry(first).received == 40_000L)
    }
}

private fun exerciseRefundDirections(context: Context, name: String) {
    delete(context, name)
    val date = LocalDate.of(2025, 4, 1)
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Bank", AccountType.BANK, null, null)
        ledger.saveAccount(null, "Wallet", AccountType.WALLET, null, null)
        val bank = ledger.snapshot.value.accounts.first { it.name == "Bank" }.id
        val wallet = ledger.snapshot.value.accounts.first { it.name == "Wallet" }.id
        fun entry(id: Long) = ledger.snapshot.value.transactions.first { it.id == id }
        fun add(direction: Direction) =
            ledger.save(null, EntryDetails(1_000, direction, "Demo Shop", Category(), noon(date), bank))
        var reference = 623456789000
        fun hear(direction: Direction): Pair<Long, String> {
            val payment = KotakPayment(2_000, direction, "Demo Store", (++reference).toString(), null)
            return checkNotNull(ledger.capture(payment, noon(date), alertKey(payment), bank)) to alertKey(payment)
        }
        fun linked(): Pair<Long, Long> {
            val purchase = add(Direction.EXPENSE)
            val refund = add(Direction.INCOME)
            ledger.linkRefund(refund, purchase)
            check(entry(refund).refundOf == purchase)
            return purchase to refund
        }
        /** Turning an entry back must not revive the link it had. */
        fun turn(id: Long, direction: Direction) = ledger.save(id, entry(id).details.copy(direction = direction))

        linked().let { (purchase, refund) ->
            turn(refund, Direction.EXPENSE)
            turn(refund, Direction.INCOME)
            check(entry(refund).refundOf == null && entry(purchase).refunded == 0L)
        }
        linked().let { (purchase, refund) ->
            turn(purchase, Direction.INCOME)
            turn(purchase, Direction.EXPENSE)
            check(entry(refund).refundOf == null && entry(purchase).refunded == 0L)
        }

        // Converting either side into a transfer.
        val (bought, _) = hear(Direction.EXPENSE)
        val (back, _) = hear(Direction.INCOME)
        ledger.linkRefund(back, bought)
        ledger.makeTransfer(bought, bank, wallet, null)
        check(entry(back).refundOf == null && entry(back).received == 2_000L)
        val other = add(Direction.EXPENSE)
        ledger.linkRefund(back, other)
        ledger.makeTransfer(back, wallet, bank, null)
        check(entry(back).refundOf == null && entry(other).refunded == 0L)

        val (lent, key) = hear(Direction.EXPENSE)
        val repaid = add(Direction.INCOME)
        ledger.linkRefund(repaid, lent)
        val before = entry(lent)
        check(ledger.completeAsTransfer(lent, key, bank, "Demo Friend", AccountType.DEBT, ""))
        check(entry(repaid).refundOf == null)
        check(ledger.undoPayment(before, key))
        check(entry(lent).details.direction == Direction.EXPENSE && entry(lent).refunded == 0L && entry(repaid).refundOf == null)
    }
}
