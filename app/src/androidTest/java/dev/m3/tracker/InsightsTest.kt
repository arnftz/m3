package dev.m3.tracker

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun exerciseInsights() {
    exerciseIncomeSources()
    exercisePayees()
    exerciseSmallAndRepeating()
}

private val may = YearMonth.of(2026, 5)

private fun entry(
    id: Long, rupees: Long, party: String = "Demo Shop", day: Int = 2, category: String = "Food",
    direction: Direction = Direction.EXPENSE, refundOf: Long? = null, splitOf: Long? = null, note: String = "",
): Transaction = Transaction(
    id,
    EntryDetails(rupees * 100, direction, party, Category(category),
        LocalDate.of(2026, 5, day).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), note = note),
    emptyList(), emptyList(), splitOf = splitOf, refundOf = refundOf,
)

private fun exerciseIncomeSources() {
    val list = applyRefunds(listOf(
        entry(1, 500),
        entry(2, 40_000, category = "Salary", direction = Direction.INCOME),
        entry(3, 700, category = "", direction = Direction.INCOME),
        entry(4, 600, category = "", direction = Direction.INCOME, refundOf = 1),
        entry(5, 50, category = "", direction = Direction.INCOME, note = "Balance adjustment"),
        entry(6, 900, direction = Direction.TRANSFER),
    ))
    check(incomeSources(list, may) == listOf(
        IncomeSource("Salary", 40_000_00), IncomeSource("No category yet", 700_00),
        IncomeSource("Extra from refunds", 100_00), IncomeSource("Balance adjustment", 50_00),
    ))
    check(incomeSources(list, may.minusMonths(1)).isEmpty())
}

private fun exercisePayees() {
    val four = listOf(entry(1, 100, "A"), entry(2, 200, "B"), entry(3, 300, "C"), entry(4, 50, "A"))
    check(topPayees(four, may).isEmpty() && biggestPayments(four, may).isEmpty())
    // Five entries, but two are parts of one payment.
    val split = four + entry(5, 400, "A", splitOf = 4)
    check(topPayees(split, may).isEmpty() && biggestPayments(split, may).isEmpty())
    val five = split + entry(6, 20, "D")
    check(topPayees(five, may).map { it.paise to it.payments } == listOf(550_00L to 2, 300_00L to 1, 200_00L to 1))
    check(biggestPayments(five, may).map { it.first.id to it.paise } == listOf(4L to 450_00L, 3L to 300_00L, 2L to 200_00L))
    // Two payees are too few; the latest title names a payee.
    val two = (1L..5).map { entry(it, 10, if (it < 3) "A" else "B") }
    check(topPayees(two, may).isEmpty())
    val renamed = five + entry(7, 1_000, "C", day = 9, note = "Rent")
    check(topPayees(renamed, may)[0].title == "Rent")
    // A refund lowers what was spent, and a fully refunded purchase is gone.
    val refunded = applyRefunds(five + entry(8, 300, direction = Direction.INCOME, refundOf = 3))
    check(topPayees(refunded, may).isEmpty() && biggestPayments(refunded, may).isEmpty())
}

private fun exerciseSmallAndRepeating() {
    val nine = (1L..6).map { entry(it, 500) } + (7L..9).map { entry(it, 199) }
    check(smallPayments(nine, may) == null)
    check(smallPayments(nine + entry(10, 200), may) == SmallPayments(3, 597_00))
    check(smallPayments((1L..10).map { entry(it, if (it < 3) 10 else 500) }, may) == null)

    val rule = RecurringRule(1, repeatKey(nine[0].details), "Demo", 500_00, Every.MONTH, LocalDate.of(2026, 5, 2), true)
    val today = LocalDate.of(2026, 5, 20)
    val paid = listOf(entry(1, 500), entry(2, 80, "Other"))
    check(repeatingSpent(paid, listOf(rule), may, today) == 500_00L)
    check(repeatingSpent(paid, listOf(rule.copy(active = false)), may, today) == null)
    check(repeatingSpent(paid, listOf(rule), may, today.plusMonths(1)) == null)
}
