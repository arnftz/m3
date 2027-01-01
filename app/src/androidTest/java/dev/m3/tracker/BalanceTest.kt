package dev.m3.tracker

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

private fun day(day: Int): LocalDate = LocalDate.of(2025, 4, day)

private fun entry(id: Long, paise: Long, direction: Direction, date: LocalDate, account: Long?, to: Long? = null) = Transaction(
    id, EntryDetails(paise, direction, "Demo Shop", Category(),
        date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), account, to),
    emptyList(), emptyList(),
)

private fun account(id: Long, type: AccountType, opening: Long?, date: LocalDate?, archived: Boolean = false) =
    Account(id, "Demo $id", type, opening, date, archived)

internal fun exerciseBalance() {
    val bank = account(1, AccountType.BANK, 100_000, day(1))
    val cash = account(2, AccountType.CASH, 10_000, day(5))
    val unset = account(3, AccountType.WALLET, null, null)
    val card = account(4, AccountType.CARD, -5_000, day(1))
    val savings = account(5, AccountType.SAVINGS, null, null)
    val later = account(6, AccountType.BANK, 1, day(25))
    val old = account(7, AccountType.BANK, 1, day(1), archived = true)
    val entries = listOf(
        entry(1, 7_000, Direction.EXPENSE, LocalDate.of(2025, 3, 30), 1),
        entry(2, 2_000, Direction.EXPENSE, day(3), 1),
        // Before the cash account opened: only the bank moves, as the cash opening already has it.
        entry(3, 1_000, Direction.TRANSFER, day(4), 1, 2),
        entry(4, 500, Direction.EXPENSE, day(4), 2),
        entry(5, 3_000, Direction.TRANSFER, day(8), 1, 2),
        entry(6, 4_000, Direction.TRANSFER, day(9), 1, 5),
        entry(7, 20_000, Direction.INCOME, day(10), 1),
        entry(8, 900, Direction.EXPENSE, day(21), 1),
        entry(9, 100, Direction.EXPENSE, day(9), null),
    )
    val snapshot = LedgerSnapshot(entries, listOf(bank, cash, unset, card, savings, later, old))
    val today = day(20)

    val money = available(snapshot, today)
    check(money.counted == listOf(bank, cash) && money.uncounted == listOf(unset, later))
    check(money.paise == 110_000L + 13_000L)
    check(bank.trackedBalance(entries, today).toPaise() == 110_000L)
    check(bank.trackedBalance(entries).toPaise() == 109_100L)

    val days = dailyBalances(money.counted, entries, today)
    check(days.first() == DayBalance(day(5), 97_000L + 10_000L))
    check(days.size == 16 && days.last() == DayBalance(today, money.paise))
    // The transfer between the two counted accounts changes nothing.
    check(days.first { it.date == day(8) }.paise == days.first { it.date == day(7) }.paise)
    check(dailyBalances(listOf(savings), entries, today).first() == DayBalance(day(9), 4_000L))
    check(dailyBalances(listOf(later), entries, today).isEmpty() && dailyBalances(emptyList(), entries, today).isEmpty())
    check(withoutAccount(entries).map { it.id } == listOf(9L))

    exerciseOwed(bank, today)

    for (one in listOf(bank, cash, savings)) {
        val flow = accountFlow(snapshot, one, YearMonth.of(2025, 4), today)
        val start = one.trackedBalance(entries, LocalDate.of(2025, 3, 31)).toPaise()
        check(start + flow.received - flow.out == one.trackedBalance(entries, today).toPaise())
    }
    check(accountFlow(snapshot, bank, YearMonth.of(2025, 4), today) == AccountFlow(20_000, 10_000, 4_000))
}

/** Money held for friends and owed on cards, apart from what the owner can spend. */
private fun exerciseOwed(bank: Account, today: LocalDate) {
    val opened = account(10, AccountType.DEBT, -5_000, day(1))
    val lender = account(11, AccountType.DEBT, null, null)
    val settled = account(12, AccountType.DEBT, null, null)
    val owing = account(13, AccountType.DEBT, 9_000, day(1))
    val card = account(14, AccountType.CARD, -700, day(1))
    val unsetCard = account(15, AccountType.CARD, null, null)
    val archived = account(16, AccountType.DEBT, -400, day(1), archived = true)
    val later = account(17, AccountType.DEBT, -400, day(25))
    val entries = listOf(
        entry(1, 8_000, Direction.TRANSFER, day(6), 11, 1),
        entry(2, 2_000, Direction.TRANSFER, day(12), 1, 11),
        entry(3, 3_000, Direction.TRANSFER, day(7), 12, 1),
        entry(4, 3_000, Direction.TRANSFER, day(9), 1, 12),
        entry(5, 300, Direction.EXPENSE, day(8), 15),
        // Owed from a day that has not come yet.
        entry(6, 1_000, Direction.TRANSFER, day(22), 10, 1),
    )
    val snapshot = LedgerSnapshot(entries, listOf(bank, opened, lender, settled, owing, card, unsetCard, archived, later))
    val now = owed(snapshot, today)
    check(now == listOf(Owed(lender, 6_000, day(6)), Owed(opened, 5_000, day(1)), Owed(card, 700, day(1))))
    val days = dailyOwed(snapshot, today)
    check(days.getValue(today) == now.sumOf { it.paise })
    check(days[day(1)] == 5_700L && days[day(6)] == 13_700L && days[day(7)] == 16_700L && days[day(9)] == 13_700L)
    check(days[day(12)] == 11_700L && day(21) !in days)

    // Borrowing and paying back move the balance and the debt together, so the owner's part stays the same.
    val friends = snapshot.copy(accounts = listOf(bank, lender, settled))
    val own = dailyBalances(listOf(bank), entries, today).map { it.paise - (dailyOwed(friends, today)[it.date] ?: 0) }
    check(own.toSet() == setOf(100_000L))
    check(available(friends, today).paise - owed(friends, today).sumOf { it.paise } == 100_000L)

    // A debt that was cleared and started again counts from the second time.
    val again = entries + entry(7, 500, Direction.TRANSFER, day(15), 12, 1)
    check(owed(friends.copy(transactions = again), today).last() == Owed(settled, 500, day(15)))

    check(owedText(now.take(1), "₹60") == "₹60 is Demo 11’s" && owedText(now.take(2), "₹110") == "₹110 for 2 people")
    check(owedText(now, "₹117") == "₹117 owed")
    check(owed(LedgerSnapshot(), today).isEmpty() && dailyOwed(LedgerSnapshot(), today).isEmpty())
}
