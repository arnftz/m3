package dev.m3.tracker

import android.content.Context
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun exerciseTrends(context: Context, name: String) {
    exerciseTrendMonths()
    exerciseTrendComparison()
    exerciseTrendLedger(context, name)
}

private fun entry(id: Long, rupees: Long, date: LocalDate, category: String = "Food",
    direction: Direction = Direction.EXPENSE, refundOf: Long? = null): Transaction = Transaction(
    id, EntryDetails(rupees * 100, direction, "Demo Shop", Category(category),
        date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()),
    emptyList(), emptyList(), refundOf = refundOf,
)

private fun day(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

private fun exerciseTrendMonths() {
    val today = day(2026, 2, 10)
    val none = trend(emptyList(), null, today)
    check(none.points.isEmpty() && none.average == null && soFar(emptyList(), today) == null)
    check(changes(emptyList(), today) == null && trendCategories(emptyList(), today).isEmpty())

    val one = trend(listOf(entry(1, 100, day(2026, 2, 1))), null, today)
    check(one.points.size == 1 && one.points[0].partial && one.average == null)

    // A gap over the new year, and a first month tracked from the 12th.
    val list = listOf(
        entry(1, 300, day(2025, 10, 12)), entry(2, 500, day(2025, 12, 31), "Travel"),
        entry(3, 100, day(2026, 2, 1)), entry(4, 1_000, day(2025, 12, 2), "", Direction.INCOME),
    )
    val all = trend(list, null, today)
    check(all.points.map { it.month } == (0L..4).map { YearMonth.of(2025, 10).plusMonths(it) })
    check(all.points.map { it.spent } == listOf(30_000L, 0, 50_000, 0, 10_000))
    check(all.points.map { it.partial } == listOf(true, false, false, false, true))
    check(all.points[2].received == 100_000L && all.from == day(2025, 10, 12))
    check(all.average == 50_000L / 3)
    val travel = trend(list, "Travel", today)
    check(travel.points.map { it.spent } == listOf(0L, 0, 50_000, 0, 0))
    check(travel.points.all { it.received == 0L })
    check(trendCategories(list, today) == listOf("Travel", "Food"))

    // Records from the 1st make the first month a full one; only twelve months are kept.
    check(!trend(listOf(entry(1, 100, day(2026, 1, 1))), null, today).points[0].partial)
    val old = listOf(entry(1, 100, day(2024, 3, 15), "Old"), entry(2, 100, day(2025, 3, 1)))
    val year = trend(old, null, today)
    check(year.points.size == 12 && year.points[0].month == YearMonth.of(2025, 3) && !year.points[0].partial)
    check(year.average == 10_000L / 11 && trendCategories(old, today) == listOf("Food"))

    val refunded = applyRefunds(listOf(
        entry(1, 1_000, day(2026, 1, 5)), entry(2, 400, day(2026, 2, 3), "", Direction.INCOME, refundOf = 1),
    ))
    val after = trend(refunded, null, today)
    check(after.points.map { it.spent } == listOf(60_000L, 0) && after.points[1].received == 0L)
}

private fun exerciseTrendComparison() {
    // The 31st is compared with the whole of a shorter month.
    val end = day(2026, 3, 31)
    val list = listOf(
        entry(1, 100, day(2026, 2, 1)), entry(2, 200, day(2026, 2, 28)), entry(3, 500, day(2026, 3, 31)),
        entry(4, 900, day(2026, 1, 31)),
    )
    check(soFar(list, end) == SoFar(50_000, 30_000))

    val today = day(2026, 2, 10)
    val mixed = listOf(
        entry(1, 100, day(2026, 1, 1), "Food"), entry(2, 800, day(2026, 1, 10), "Gone"),
        entry(3, 5_000, day(2026, 1, 11), "Later"), entry(4, 149, day(2026, 2, 2), "Food"),
        entry(5, 1_200, day(2026, 2, 3), "New"), entry(6, 50, day(2026, 2, 4), ""),
        entry(7, 700, day(2026, 2, 11), "Future"),
    )
    check(soFar(mixed, today) == SoFar(139_900, 90_000))
    check(changes(mixed, today) == listOf(
        CategoryChange("New", 120_000, 0), CategoryChange("Gone", 0, 80_000), CategoryChange("", 5_000, 0),
    ))
    val many = listOf(entry(1, 1, day(2026, 1, 1))) + (2L..9).map { entry(it, it * 100, day(2026, 2, 2), "C$it") }
    check(changes(many, today)?.map { it.category } == listOf("C9", "C8", "C7", "C6", "C5"))

    // Last month must be tracked from its 1st.
    val late = listOf(entry(1, 100, day(2026, 1, 2)), entry(2, 100, day(2026, 2, 2)))
    check(soFar(late, today) == null && changes(late, today) == null)
}

private fun exerciseTrendLedger(context: Context, name: String) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        ledger.saveAccount(null, "Bank", AccountType.BANK, 10_00_000, day(2025, 1, 1))
        ledger.saveAccount(null, "Savings", AccountType.SAVINGS, 0, day(2025, 1, 1))
        val accounts = ledger.snapshot.value.accounts
        val bank = accounts.first { it.type == AccountType.BANK }.id
        val savings = accounts.first { it.type == AccountType.SAVINGS }.id
        ledger.save(null, entry(0, 100, day(2025, 1, 1)).details.copy(accountId = bank))
        ledger.save(null, entry(0, 900, day(2025, 2, 2), "", Direction.TRANSFER).details
            .copy(accountId = bank, destinationId = savings))
        val entries = ledger.snapshot.value.transactions
        val today = day(2025, 2, 20)
        check(trend(entries, null, today).points.map { it.spent to it.received } == listOf(10_000L to 0L, 0L to 0L))
        check(soFar(entries, today) == SoFar(0, 10_000))
        check(trendCategories(entries, today) == listOf("Food"))
    }
    delete(context, name)
}
