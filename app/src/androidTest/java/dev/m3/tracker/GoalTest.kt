package dev.m3.tracker

import android.content.Context
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

internal fun exerciseGoals(context: Context, name: String) {
    exerciseGoalProgress()
    exerciseGoalStorage(context, name)
    delete(context, name)
}

private fun exerciseGoalProgress() {
    val today = LocalDate.of(2026, 5, 10)
    val august = LocalDate.of(2026, 8, 1)
    fun progress(balance: String, date: LocalDate? = august, on: LocalDate = today) =
        goalProgress(50_000_00, date, BigDecimal(balance), on)
    fun text(balance: String, date: LocalDate? = august, on: LocalDate = today) =
        goalText(50_000_00, date, BigDecimal(balance), on)
    fun BigDecimal?.sameAs(value: String) = this != null && compareTo(BigDecimal(value)) == 0

    // May to August is four months.
    progress("18000").let {
        check(it.state == GoalState.ON_THE_WAY && it.share == 0.36f)
        check(it.left.sameAs("32000") && it.monthly.sameAs("8000"))
    }
    check(text("18000") == "₹18,000 of ₹50,000, about ₹8,000 a month to reach it by August")
    progress("18000", null).let { check(it.state == GoalState.ON_THE_WAY && it.monthly == null) }
    check(text("18000", null) == "₹18,000 of ₹50,000")

    for (balance in listOf("50000", "61000")) {
        progress(balance).let { check(it.state == GoalState.REACHED && it.share == 1f && it.monthly == null) }
        check(progress(balance).left.signum() == 0)
        check(text(balance) == "Goal of ₹50,000 reached")
    }
    // Reached stays reached after the date.
    check(progress("50000", on = LocalDate.of(2026, 9, 1)).state == GoalState.REACHED)

    val later = LocalDate.of(2026, 8, 2)
    progress("18000", on = later).let { check(it.state == GoalState.PAST_DATE && it.monthly == null) }
    check(text("18000", on = later) == "₹18,000 of ₹50,000. The date you set was 1 Aug")
    check(text("18000", on = LocalDate.of(2027, 1, 1)) == "₹18,000 of ₹50,000. The date you set was 1 Aug 2026")
    // The day itself still counts, as one month.
    progress("18000", on = august).let { check(it.state == GoalState.ON_THE_WAY && it.monthly.sameAs("32000")) }

    // Below zero is nothing saved.
    progress("-200").let { check(it.share == 0f && it.left.sameAs("50000")) }
    check(text("-200", null) == "₹0 of ₹50,000")

    // Across a year: November 2026 to February 2027 is four months.
    val february = LocalDate.of(2027, 2, 15)
    val november = LocalDate.of(2026, 11, 30)
    check(progress("10000", february, november).monthly.sameAs("10000"))
    check(text("10000", february, november) == "₹10,000 of ₹50,000, about ₹10,000 a month to reach it by February 2027")
    // The last day of a month counts that whole month, and the first of the next is a second one.
    val last = LocalDate.of(2026, 1, 31)
    check(progress("0", last, last).monthly.sameAs("50000"))
    check(progress("0", LocalDate.of(2026, 2, 1), last).monthly.sameAs("25000"))

    // Rounded up to whole rupees.
    check(progress("0", LocalDate.of(2026, 7, 1)).monthly.sameAs("16667"))
    check(progress("49999.50").monthly.sameAs("1"))
}

private fun exerciseGoalStorage(context: Context, name: String) {
    delete(context, name)
    val opened = LocalDate.of(2025, 1, 1)
    val by = LocalDate.of(2025, 8, 1)
    Ledger.forDatabase(context, name).use { ledger ->
        fun account(named: String) = ledger.snapshot.value.accounts.first { it.name == named }
        ledger.saveAccount(null, "Pot", AccountType.SAVINGS, 1_000_00, opened, 50_000_00, by)
        ledger.saveAccount(null, "Bank", AccountType.BANK, 2_000_00, opened, 50_000_00, by)
        check(account("Bank").goalPaise == null && account("Bank").goalDate == null)
        val pot = account("Pot")
        check(pot.goalPaise == 50_000_00L && pot.goalDate == by && pot.openingPaise == 1_000_00L)

        ledger.save(null, EntryDetails(500_00, Direction.TRANSFER, "Pot", Category(),
            opened.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), account("Bank").id, pot.id))
        fun balance() = account("Pot").trackedBalance(ledger.snapshot.value.transactions)
        check(balance().compareTo(BigDecimal("1500")) == 0)

        // Nothing else that happens to the account loses the goal.
        ledger.archive(pot.id, true)
        ledger.archive(pot.id, false)
        check(ledger.bankAccount("Pot") == pot.id)
        ledger.cashAccount()
        ledger.refresh()
        check(account("Pot").let { it.goalPaise == 50_000_00L && it.goalDate == by })

        fun refused(goal: Long?, date: LocalDate?, type: AccountType = AccountType.SAVINGS) = check(runCatching {
            ledger.saveAccount(pot.id, "Pot", type, 1_000_00, opened, goal, date)
        }.isFailure)
        refused(0, null)
        refused(-1, by)
        refused(null, by)
        refused(null, by, AccountType.BANK)
        check(account("Pot").let { it.type == AccountType.SAVINGS && it.goalPaise == 50_000_00L && it.goalDate == by })

        ledger.saveAccount(pot.id, "Pot", AccountType.SAVINGS, 1_000_00, opened, 40_000_00)
        check(account("Pot").let { it.goalPaise == 40_000_00L && it.goalDate == null })
        ledger.saveAccount(pot.id, "Pot", AccountType.SAVINGS, 1_000_00, opened, 40_000_00, by)
        check(balance().compareTo(BigDecimal("1500")) == 0)
        ledger.saveAccount(pot.id, "Pot", AccountType.WALLET, 1_000_00, opened, 40_000_00, by)
        check(account("Pot").let { it.goalPaise == null && it.goalDate == null })
        // Changing back does not bring the old goal with it.
        ledger.saveAccount(pot.id, "Pot", AccountType.SAVINGS, 1_000_00, opened)
        check(account("Pot").let { it.goalPaise == null && it.goalDate == null && it.openingPaise == 1_000_00L })
        check(balance().compareTo(BigDecimal("1500")) == 0)
    }
}
