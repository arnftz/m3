package dev.m3.tracker

import android.content.Context
import java.time.LocalDate
import java.time.ZoneId

private val outingDay: LocalDate = LocalDate.of(2025, 4, 10)
private fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

internal fun exerciseOutings(context: Context, name: String) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        fun all() = ledger.snapshot.value.transactions
        fun entry(id: Long) = all().first { it.id == id }
        fun friend(called: String) = ledger.snapshot.value.accounts.first { it.name == called }.id
        ledger.saveAccount(null, "Bank", AccountType.BANK, 50_00_000, LocalDate.of(2025, 1, 1))
        val bank = ledger.snapshot.value.accounts.single().id
        fun spend(paise: Long, party: String, category: String, time: Long) =
            ledger.save(null, EntryDetails(paise, Direction.EXPENSE, party, Category(category), time, bank))
        val cover = spend(100, "Cover", "Food", at(outingDay.minusDays(1), 21))
        val bill = spend(5_000, "Bistro", "Food", at(outingDay, 16))
        val metro = spend(60, "Metro", "Transport", at(outingDay, 18))
        val other = spend(50, "Repair", "Utilities", at(outingDay, 13))
        ledger.split(bill, listOf(SplitPart(1_000, Category("Food")), SplitPart(2_000, friend = "Ravi"), SplitPart(2_000, friend = "Kabir")))
        fun back(from: String, paise: Long, time: Long) =
            ledger.save(null, EntryDetails(paise, Direction.TRANSFER, from, Category(), time, friend(from), bank))
        val ravi = back("Ravi", 2_000, at(outingDay, 17))
        val spent = all().sumOf { it.spent }
        val balance = ledger.snapshot.value.accounts.first { it.id == bank }.trackedBalance(all())

        // A part of a split stands for the whole payment.
        val part = all().first { it.splitOf == bill }.id
        check(runCatching { ledger.saveOuting(null, " ", setOf(bill)) }.isFailure)
        check(runCatching { ledger.saveOuting(null, "Trip", emptySet()) }.isFailure)
        check(ledger.snapshot.value.outings.isEmpty())
        val outing = ledger.saveOuting(null, " Plan ", setOf(cover, part, metro, ravi))
        check(ledger.snapshot.value.outings == listOf(Outing(outing, "Plan")))
        fun members() = all().filter { it.outing == outing }
        check(members().map { it.id }.toSet() == all().map { it.id }.toSet() - other)

        // Nothing about the money changes.
        check(all().sumOf { it.spent } == spent)
        check(ledger.snapshot.value.accounts.first { it.id == bank }.trackedBalance(all()).compareTo(balance) == 0)

        fun summary() = outingSummary(members(), ledger.snapshot.value.accounts)
        check(summary().mine == 1_160L && summary().paid == 5_160L && summary().back == 2_000L && summary().left == 2_000L)
        check(summary().mine + summary().back + summary().left == summary().paid)
        check(summary().categories.map { it.name to it.paise } == listOf("Food" to 1_100L, "Transport" to 60L))
        check(summary().friends.map { it.account.name to it.left } == listOf("Kabir" to 2_000L, "Ravi" to 0L))

        // One row, at the last money spent, and one in a list that only has the day before.
        var lines = listLines(all(), ledger.snapshot.value)
        check(lines.size == 2 && (lines.first() as OutingLine).let { it.time == at(outingDay, 18) && it.members.size == 6 })
        val earlier = all().filter { localDate(it.details.time) < outingDay }
        check((listLines(earlier, ledger.snapshot.value).single() as OutingLine).time == at(outingDay.minusDays(1), 21))

        // A late repayment joins without moving the row, and paying too much is not hidden.
        val kabir = back("Kabir", 2_500, at(outingDay.plusDays(4), 9))
        ledger.saveOuting(outing, "Weekend", members().map { it.id }.toSet() + kabir)
        check(ledger.snapshot.value.outings.single().name == "Weekend" && summary().left == 0L && summary().extra == 500L)
        check(summary().mine + summary().back + summary().left == summary().paid)
        lines = listLines(all(), ledger.snapshot.value)
        check(lines.size == 2 && lines.first().time == at(outingDay, 18))

        // Splitting again keeps the whole payment in the group.
        ledger.split(bill, listOf(SplitPart(4_000, Category("Food")), SplitPart(1_000, friend = "Ravi")))
        check(all().filter { it.splitOf == bill }.all { it.outing == outing })
        ledger.unsplit(bill)
        check(entry(bill).outing == outing)

        // It is part of the database and the export.
        ledger.refresh()
        check(Backup.csv(ledger.snapshot.value).lines().count { it.endsWith("\"Weekend\"") } == members().size)

        // Removing payments, ungrouping, and a group that loses its last payment.
        ledger.saveOuting(outing, "Weekend", setOf(bill, metro))
        check(members().map { it.id }.toSet() == setOf(bill, metro) && entry(cover).outing == null)
        val before = all().size
        ledger.removeOuting(outing)
        check(all().size == before && all().all { it.outing == null } && ledger.snapshot.value.outings.isEmpty())
        ledger.saveOuting(null, "Short", setOf(other))
        ledger.delete(other)
        check(ledger.snapshot.value.outings.isEmpty())
    }
    delete(context, name)
}
