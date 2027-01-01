package dev.m3.tracker

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun exerciseFlow() {
    exerciseMonthFlow()
    exerciseStillDue()
}

private const val BANK = 1L
private const val CARD = 2L
private const val SAVED = 3L
private const val SECOND_SAVED = 4L
private const val FRIEND = 5L

private fun day(text: String): LocalDate = LocalDate.parse(text)

private fun account(id: Long, type: AccountType) =
    Account(id, "Demo $id", type, 1_000_000, day("2027-01-01"), false)

private val accounts = listOf(account(BANK, AccountType.BANK), account(CARD, AccountType.CARD),
    account(SAVED, AccountType.SAVINGS), account(SECOND_SAVED, AccountType.SAVINGS), account(FRIEND, AccountType.DEBT))

private fun entry(
    id: Long, date: String, paise: Long, direction: Direction = Direction.EXPENSE, party: String = "Demo Shop",
    from: Long? = BANK, to: Long? = null, splitOf: Long? = null, refundOf: Long? = null,
) = Transaction(id, EntryDetails(paise, direction, party, Category(),
    day(date).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), from, to),
    emptyList(), emptyList(), splitOf = splitOf, refundOf = refundOf)

private fun move(id: Long, paise: Long, from: Long, to: Long) =
    entry(id, "2027-01-10", paise, Direction.TRANSFER, from = from, to = to)

private fun exerciseMonthFlow() {
    val month = YearMonth.of(2027, 1)
    fun flow(vararg entries: Transaction) =
        monthFlow(LedgerSnapshot(applyRefunds(entries.toList()), accounts), month)

    val salary = entry(1, "2027-01-01", 500_000, Direction.INCOME)
    val purchase = entry(2, "2027-01-05", 30_000)
    // Refunded the next month, it still lowers the month of the purchase.
    val refund = entry(3, "2027-02-02", 10_000, Direction.INCOME, refundOf = 2)
    check(flow(salary, purchase, refund) == MonthFlow(500_000, 20_000, 0, 0))
    check(flow(salary, purchase, refund).left == 480_000L)
    val over = entry(4, "2027-01-06", 35_000, Direction.INCOME, refundOf = 2)
    check(flow(purchase, over) == MonthFlow(5_000, 0, 0, 0))

    // A split: own part is spending, the friend's part is lent.
    val mine = entry(5, "2027-01-08", 4_000)
    val theirs = entry(6, "2027-01-08", 6_000, Direction.TRANSFER, to = FRIEND, splitOf = 5)
    check(flow(mine, theirs) == MonthFlow(0, 4_000, 0, 6_000))

    check(flow(move(7, 50_000, BANK, SAVED), move(8, 20_000, SAVED, BANK)).saved == 30_000L)
    check(flow(move(9, 20_000, SAVED, BANK)).saved == -20_000L)
    check(flow(move(10, 20_000, SAVED, SECOND_SAVED)).saved == 0L)
    check(flow(move(11, 9_000, BANK, FRIEND), move(12, 4_000, FRIEND, BANK)).lent == 5_000L)
    check(flow(move(13, 4_000, FRIEND, BANK)) == MonthFlow(0, 0, 0, -4_000))
}

private fun rule(party: String, anchor: String, paise: Long, every: Every = Every.MONTH, active: Boolean = true) =
    RecurringRule(paise, party, party, paise, every, day(anchor), active)

private fun exerciseStillDue() {
    val today = day("2027-01-12")
    fun due(rules: List<RecurringRule>, vararg entries: Transaction) =
        stillDue(LedgerSnapshot(entries.toList(), accounts, recurring = rules), today)

    // Every remaining week counts: the 11th (late, shown today), 18th and 25th.
    val weekly = rule("weekly", "2027-01-04", 100, Every.WEEK)
    val paidFirst = entry(1, "2027-01-04", 100, party = "weekly")
    val weeks = due(listOf(weekly), paidFirst)
    check(weeks.paise == 300L && weeks.count == 3 && weeks.onCard == 0L)
    check(weeks.dates.map { it.first } == listOf(today, day("2027-01-18"), day("2027-01-25")))

    val late = due(listOf(rule("rent", "2027-01-05", 200)))
    check(late.dates == listOf(today to 200L))
    check(due(listOf(rule("rent", "2027-01-05", 200)), entry(2, "2027-01-05", 200, party = "rent")).count == 0)
    check(due(listOf(rule("rent", "2027-01-20", 200, active = false))).count == 0)
    check(due(listOf(rule("rent", "2027-02-01", 200))).count == 0)

    val card = due(listOf(rule("music", "2027-01-20", 499)), entry(3, "2026-12-20", 499, party = "music", from = CARD))
    check(card.onCard == 499L && card.paise == 0L && card.count == 0 && card.dates.isEmpty())

    // Paid ahead of its date: the bill is settled, and the money is counted once, on the day it leaves.
    val ahead = due(listOf(rule("gym", "2027-01-20", 700)), entry(4, "2027-01-19", 700, party = "gym"))
    check(ahead.paise == 700L && ahead.count == 1 && ahead.dates == listOf(day("2027-01-19") to 700L))
    // A later week already entered is not counted twice.
    val both = due(listOf(weekly), paidFirst, entry(5, "2027-01-25", 100, party = "weekly"))
    check(both.paise == 300L && both.count == 3)
    check(due(emptyList(), entry(6, "2027-02-01", 900), entry(7, "2027-01-20", 900, from = CARD)).paise == 0L)
}
