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

    for (one in listOf(bank, cash, savings)) {
        val flow = accountFlow(snapshot, one, YearMonth.of(2025, 4), today)
        val start = one.trackedBalance(entries, LocalDate.of(2025, 3, 31)).toPaise()
        check(start + flow.received - flow.out == one.trackedBalance(entries, today).toPaise())
    }
    check(accountFlow(snapshot, bank, YearMonth.of(2025, 4), today) == AccountFlow(20_000, 10_000, 4_000))
}
