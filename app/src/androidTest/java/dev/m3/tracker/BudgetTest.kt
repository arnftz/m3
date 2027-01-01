package dev.m3.tracker

import android.content.Context
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal fun exerciseBudgets(context: Context, name: String) {
    delete(context, name)
    exerciseBudgetLevels()
    exerciseBudgetNews()
    exerciseBudgetPace()
    exerciseBudgetLedger(context, name)
    delete(context, name)
}

private fun noon(date: LocalDate): Long = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

private fun spend(id: Long, paise: Long, date: LocalDate, category: String = "Food") = Transaction(
    id, EntryDetails(paise, Direction.EXPENSE, "Demo Shop", Category(category), noon(date)), emptyList(), emptyList(),
)

private fun exerciseBudgetLevels() {
    fun level(spent: Long) = BudgetStatus("Food", 10_000, spent).level
    check(level(7_900) == BudgetLevel.NONE && level(7_999) == BudgetLevel.NONE)
    check(level(8_000) == BudgetLevel.NEAR && level(10_000) == BudgetLevel.NEAR && level(10_001) == BudgetLevel.OVER)
    val over = BudgetStatus("Food", 10_000, 15_000)
    check(over.share == 1f && over.left == -5_000L)

    val january = YearMonth.of(2027, 1)
    val entries = listOf(spend(1, 9_000, LocalDate.of(2027, 1, 3)), spend(2, 1_000, LocalDate.of(2027, 1, 4), "Fun"))
    val snapshot = LedgerSnapshot(entries, budgets = mapOf("Fun" to 10_000, "Gift" to 500, "Food" to 10_000, "" to 100_000))
    val statuses = budgetStatuses(snapshot, january)
    check(statuses.map { it.category } == listOf("", "Food", "Fun", "Gift"))
    check(statuses.map { it.spent } == listOf(10_000L, 9_000L, 1_000L, 0L))
    check(budgetStatuses(snapshot, january.plusMonths(1)).all { it.spent == 0L && it.level == BudgetLevel.NONE })
    check(budgetStatuses(LedgerSnapshot(entries), january).isEmpty())
    check(budgetWarning(statuses)!!.startsWith("Food: ") && budgetWarning(statuses.drop(2)) == null)

    // The first tracked month counts only when it starts on the 1st.
    val history = listOf(spend(1, 50_000, LocalDate.of(2027, 1, 5)), spend(2, 30_000, LocalDate.of(2027, 2, 5)),
        spend(3, 10_000, LocalDate.of(2027, 3, 5)))
    val april = LocalDate.of(2027, 4, 10)
    check(usualSpending(history, "Food", april) == 20_000L && usualSpending(history, "", april) == 20_000L)
    check(usualSpending(history, "Food", LocalDate.of(2027, 2, 10)) == null)
    check(usualSpending(history + spend(4, 1, LocalDate.of(2027, 1, 1), "Fun"), "Food", april) == 30_000L)
    check(usualSpending(emptyList(), "Food", april) == null)
}

private fun exerciseBudgetPace() {
    val names = listOf("🍜 Food", "Fun", "🎁 gift")
    check(storedName(names, "food") == "🍜 Food" && storedName(names, "🍔 FOOD ") == "🍜 Food")
    check(storedName(names, "🎉 fun") == "Fun" && storedName(names, "Gift") == "🎁 gift")
    check(storedName(names, " Pet care ") == "Pet care")
    check(storedName(listOf("🍜 Food", "Food"), "food") == "Food")

    val may = YearMonth.of(2027, 5)
    val normal = LocalDate.of(2027, 5, 22)
    val last = LocalDate.of(2027, 5, 31)
    check(dailyAllowance(1_142_000, may, normal) == 114_200L && dailyAllowance(100_099, may, normal) == 10_000L)
    check(dailyAllowance(136_050, may, last) == 136_000L)
    check(dailyAllowance(-1, may, normal) == null && dailyAllowance(100, may.minusMonths(1), normal) == null)
    val food = BudgetStatus("Food", 700_000, 564_000)
    check(budgetPace(food, may, normal) == "${inr(136_000)} left, ${inr(13_600)} a day")
    check(budgetPace(food, may, last) == "${inr(136_000)} left for today")
    check(budgetPace(food, may, LocalDate.of(2027, 6, 2)) == "${inr(136_000)} under")
    check(budgetPace(BudgetStatus("Food", 200_000, 218_000), may, normal) == "${inr(18_000)} over")

    val partway = listOf(spend(1, 100, LocalDate.of(2027, 1, 12)))
    check(countedFrom(partway, YearMonth.of(2027, 1)) == LocalDate.of(2027, 1, 12))
    check(countedFrom(partway, YearMonth.of(2027, 2)) == null && countedFrom(emptyList(), may) == null)
    check(countedFrom(listOf(spend(1, 100, LocalDate.of(2027, 1, 1))), YearMonth.of(2027, 1)) == null)
}

private fun exerciseBudgetNews() {
    val january = YearMonth.of(2027, 1)
    val near = "2027-01|NEAR|Food"
    val over = "2027-01|OVER|Food"
    fun news(spent: Long, told: Set<String>, month: YearMonth = january, changed: String? = null) =
        budgetAlerts(listOf(BudgetStatus("Food", 10_000, spent)), month, told, changed)

    check(news(7_900, emptySet()).let { it.notify.isEmpty() && it.told.isEmpty() })
    val first = news(8_000, emptySet())
    check(first.notify.map { it.key } == listOf(near) && first.told == setOf(near))
    check(news(9_000, first.told).notify.isEmpty())
    val second = news(10_001, first.told)
    check(second.notify.map { it.key } == listOf(over) && second.told == setOf(near, over))
    check(news(11_000, second.told).notify.isEmpty())
    // Money coming back takes the message down.
    check(news(9_000, second.told).let { it.cancel == setOf(over) && it.told == second.told && it.notify.isEmpty() })
    check(news(1_000, second.told).let { it.cancel == setOf(near, over) && it.told == second.told })
    // Back up again in the same month: already said, unless the budget itself was changed in between.
    check(news(12_000, news(1_000, second.told).told).notify.isEmpty())
    check(news(1_000, second.told, changed = "Food").told.isEmpty())
    check(news(12_000, emptySet()).let { it.notify.map { alert -> alert.key } == listOf(over) && it.told == setOf(near, over) })
    check(news(12_000, emptySet(), changed = "Food").let { it.notify.isEmpty() && it.told == setOf(near, over) })
    // Last month is forgotten, and this month speaks again.
    val february = news(8_000, second.told, january.plusMonths(1))
    check(february.notify.size == 1 && february.cancel.isEmpty() && february.told == setOf("2027-02|NEAR|Food"))
    // Changing one budget starts only that one afresh: the others stay said, and may still speak.
    val fun90 = BudgetStatus("Fun", 10_000, 9_000)
    val both = listOf(BudgetStatus("Food", 10_000, 9_000), fun90)
    val saidBoth = budgetAlerts(both, january, emptySet()).told
    // Food is raised while Fun is back under its limit; Fun going up again must not be said twice.
    val dipped = budgetAlerts(listOf(both[0], BudgetStatus("Fun", 10_000, 1_000)), january, saidBoth).told
    val raised = budgetAlerts(listOf(BudgetStatus("Food", 20_000, 9_000), BudgetStatus("Fun", 10_000, 1_000)),
        january, dipped, "Food")
    check(raised.cancel == setOf(near, "2027-01|NEAR|Fun") && raised.told == setOf("2027-01|NEAR|Fun"))
    check(budgetAlerts(both, january, raised.told).notify.map { it.key } == listOf(near))
    val other = budgetAlerts(both, january, setOf(near), "Food")
    check(other.notify.map { it.status.category } == listOf("Fun") && other.told == saidBoth)
    // All spending is the blank name.
    check(budgetAlerts(listOf(BudgetStatus("", 10_000, 9_000), fun90), january, emptySet(), "").notify
        .map { it.status.category } == listOf("Fun"))
    // A removed budget.
    check(budgetAlerts(emptyList(), january, second.told).let { it.cancel == second.told && it.told == second.told })
}

private fun exerciseBudgetLedger(context: Context, name: String) {
    val january = YearMonth.of(2027, 1)
    Ledger.forDatabase(context, name).use { ledger ->
        val purchase = ledger.save(null, EntryDetails(9_000, Direction.EXPENSE, "Demo Shop", Category("Food"),
            noon(LocalDate.of(2027, 1, 3))))
        check(ledger.setBudget("", 100_000) == "" && ledger.setBudget(" food ", 5_000) == "Food")
        check(ledger.setBudget("Food", 8_000) == "Food")
        check(runCatching { ledger.setBudget("Fun", 0) }.isFailure)
        check(runCatching { ledger.setBudget("  ", 100) }.isFailure)
        check(ledger.snapshot.value.budgets == mapOf("" to 100_000L, "Food" to 8_000L))
        fun food() = budgetStatuses(ledger.snapshot.value, january).first { it.category == "Food" }
        check(food().level == BudgetLevel.OVER)
        // A refund lowers the month of the purchase.
        val entries = ledger.snapshot.value.transactions
        val refund = Transaction(purchase + 1, EntryDetails(3_000, Direction.INCOME, "Demo Shop", Category(),
            noon(LocalDate.of(2027, 2, 2))), emptyList(), emptyList(), refundOf = purchase)
        val refunded = ledger.snapshot.value.copy(transactions = applyRefunds(entries + refund))
        check(budgetStatuses(refunded, january).first { it.category == "Food" }.let {
            it.spent == 6_000L && it.level == BudgetLevel.NONE
        })
        ledger.removeBudget("")
        ledger.removeBudget("Food")
        check(ledger.snapshot.value.budgets.isEmpty())

        fun offered() = ledger.snapshot.value.options.getValue(Direction.EXPENSE).map { it.name }
        check(ledger.setBudget("  Pet care ", 150_000) == "Pet care" && "Pet care" in offered())
        check(ledger.setBudget("PET CARE", 200_000) == "Pet care")
        check(ledger.snapshot.value.budgets == mapOf("Pet care" to 200_000L) && offered().count { it == "Pet care" } == 1)
        check(ledger.snapshot.value.loaded)
    }
}
