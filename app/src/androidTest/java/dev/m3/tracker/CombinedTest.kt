package dev.m3.tracker

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** The features used on the same payment: each is tested alone elsewhere. */
internal fun exerciseCombined(context: Context, name: String) {
    delete(context, name)
    fun at(day: LocalDate) = day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val january = YearMonth.of(2027, 1)
    Ledger.forDatabase(context, name).use { ledger ->
        fun snapshot() = ledger.snapshot.value
        fun entry(id: Long) = snapshot().transactions.first { it.id == id }
        fun balance(account: String) = snapshot().accounts.first { it.name == account }.trackedBalance(snapshot().transactions)
        ledger.saveAccount(null, "Bank", AccountType.BANK, 1_000_000, LocalDate.of(2027, 1, 1))
        val bank = snapshot().accounts.single()
        val payment = KotakPayment(100_000, Direction.EXPENSE, "DEMO MART", "523456789001", null)
        val key = "kotak:EXPENSE:523456789001"
        val id = checkNotNull(ledger.capture(payment, at(january.atDay(5)), key, bank.id))

        ledger.split(id, listOf(SplitPart(60_000, Category("Food")), SplitPart(10_000, Category("Gift")),
            SplitPart(30_000, friend = "Demo Friend")))
        val gift = snapshot().transactions.first { it.details.category.name == "Gift" }
        ledger.save(gift.id, gift.details.copy(notes = "For a birthday", tags = listOf("party")))
        ledger.split(id, listOf(SplitPart(50_000, Category("Food")), SplitPart(20_000, Category("Gift")),
            SplitPart(30_000, friend = "Demo Friend")))
        snapshot().transactions.first { it.details.category.name == "Gift" }.details
            .let { check(it.paise == 20_000L && it.notes == "For a birthday" && it.tags == listOf("party")) }

        // Money back for one part lowers that part's budget, and never the bank balance.
        ledger.setBudget("", 70_000)
        ledger.setBudget("Food", 50_000)
        check(budgetStatuses(snapshot(), january).all { it.level == BudgetLevel.NEAR })
        ledger.checkBalance(bank.id, 900_000, at(january.atDay(6)))
        val refund = ledger.save(null, EntryDetails(20_000, Direction.INCOME, "DEMO MART", Category(), at(january.atDay(9)), bank.id))
        ledger.linkRefund(refund, id)
        val statuses = budgetStatuses(snapshot(), january)
        check(statuses.first { it.category == "Food" }.spent == 30_000L && statuses.first().spent == 50_000L)
        check(balance("Bank").compareTo(BigDecimal("9200")) == 0 && balance("Demo Friend").compareTo(BigDecimal("300")) == 0)
        check(checkNotNull(latestCheck(snapshot().accounts.first { it.id == bank.id }, snapshot().checks, snapshot().transactions)).matches)
        check(runCatching { ledger.unsplit(id) }.exceptionOrNull() is IllegalArgumentException)
        check(ledger.capture(payment, at(january.atDay(10)), key) == null)

        // A split bill is one payment of its rule.
        ledger.saveRecurring(null, repeatKey(entry(id).details), "Groceries", 100_000, Every.MONTH, LocalDate.of(2026, 12, 5))
        check(checkNotNull(current(snapshot().recurring.single(), snapshot().transactions, january.atDay(12))).paid != null)
        check(trend(snapshot().transactions, null, january.atDay(20)).points.single().spent == 50_000L)

        // Everything comes back from a backup.
        ledger.saveAccount(null, "Trip", AccountType.SAVINGS, null, null, 500_000, LocalDate.of(2027, 8, 1))
        val kept = snapshot()
        val zip = ByteArrayOutputStream().also { Backup.write(context, ledger, it) }.toByteArray()
        ledger.linkRefund(refund, null)
        ledger.unsplit(id)
        check(entry(id).spent == 100_000L && snapshot().transactions.size == 2)
        check(balance("Bank").compareTo(BigDecimal("9200")) == 0 && balance("Demo Friend").signum() == 0)
        ledger.delete(id)
        ledger.removeBudget("")
        ledger.removeBudget("Food")
        Backup.restore(context, ledger, ByteArrayInputStream(zip))
        check(snapshot() == kept)
    }
    delete(context, name)
}
