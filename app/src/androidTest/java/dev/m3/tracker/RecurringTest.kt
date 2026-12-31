package dev.m3.tracker

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

internal fun exerciseRecurring(context: Context, name: String) {
    exerciseDueDates()
    exercisePaid()
    exerciseSuggestions()
    exerciseReminders()
    exerciseRuleStorage(context, name)
    delete(context, name)
}

private fun day(text: String): LocalDate = LocalDate.parse(text)

private fun rule(anchor: String, every: Every = Every.MONTH, paise: Long = 10_000, active: Boolean = true, id: Long = 1) =
    RecurringRule(id, "demo landlord", "Rent", paise, every, day(anchor), active)

private fun paid(
    id: Long, date: String, paise: Long = 10_000, party: String = "Demo  Landlord", direction: Direction = Direction.EXPENSE,
    note: String = "",
) = Transaction(id, EntryDetails(paise, direction, party, Category(),
    day(date).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), note = note), emptyList(), emptyList())

private fun exerciseDueDates() {
    val end = rule("2025-01-31")
    check((0L..3L).map { end.due(it) } == listOf("2025-01-31", "2025-02-28", "2025-03-31", "2025-04-30").map(::day))
    check(rule("2028-01-31").due(1) == day("2028-02-29"))
    val leap = rule("2028-02-29", Every.YEAR)
    check(leap.due(1) == day("2029-02-28") && leap.due(4) == day("2032-02-29"))
    check(rule("2025-12-29", Every.WEEK).due(1) == day("2026-01-05"))
    // The period moves on ten days before the next date, three for a weekly rule.
    check(current(end, emptyList(), day("2025-02-17"))?.date == day("2025-01-31"))
    check(current(end, emptyList(), day("2025-02-18"))?.date == day("2025-02-28"))
    val weekly = rule("2025-01-06", Every.WEEK)
    check(current(weekly, emptyList(), day("2025-01-09"))?.date == day("2025-01-06"))
    check(current(weekly, emptyList(), day("2025-01-10"))?.date == day("2025-01-13"))
    check(current(rule("2025-06-01"), emptyList(), day("2025-01-01"))?.date == day("2025-06-01"))
    check(current(rule("2025-01-01", active = false), emptyList(), day("2025-01-01")) == null)
}

private fun exercisePaid() {
    val rent = rule("2025-01-05")
    val rules = listOf(rent)
    val first = paid(1, "2025-01-05")
    check(current(rent, listOf(first), day("2025-01-20"))?.paid == first)
    check(comingUp(rules, listOf(first), day("2025-01-30")).single().date == day("2025-02-05"))
    check(comingUp(rules, listOf(first), day("2025-01-28")).isEmpty())
    // Ten days early counts, eleven does not. A changed amount and a transfer count too.
    check(comingUp(rules, listOf(first, paid(2, "2025-01-26", 99)), day("2025-02-01")).isEmpty())
    check(comingUp(rules, listOf(first, paid(2, "2025-01-25")), day("2025-02-01")).size == 1)
    check(comingUp(rules, listOf(paid(2, "2025-02-01", direction = Direction.TRANSFER)), day("2025-02-01")).isEmpty())
    check(comingUp(rules, listOf(paid(2, "2025-02-01", direction = Direction.INCOME)), day("2025-02-01")).size == 1)
    check(comingUp(rules, listOf(paid(2, "2025-02-01", party = "", note = "Demo Landlord")), day("2025-02-01")).isEmpty())
    // Late stays listed until it is paid.
    check(comingUp(rules, listOf(first), day("2025-02-08")).single().date == day("2025-02-05"))
    check(comingUp(rules, listOf(first, paid(2, "2025-02-08")), day("2025-02-08")).isEmpty())
    check(dueLabel(day("2025-02-05"), day("2025-02-08")) == "3 days late")
    check(dueLabel(day("2025-02-05"), day("2025-02-04")) == "Due tomorrow")
    check(dueLabel(day("2025-02-05"), day("2025-02-05")) == "Due today")
    check(dueLabel(day("2026-01-05"), day("2025-12-31")) == "Due Mon 5 Jan")
    val all = listOf(rule("2025-01-01", paise = 1_200_000), rule("2025-01-01", Every.WEEK, 30_000),
        rule("2025-01-01", Every.YEAR, 120_000), rule("2025-01-01", paise = 500, active = false))
    check(monthlyTotal(all) == 1_200_000L + 130_000 + 10_000)
}

private fun exerciseSuggestions() {
    val today = day("2025-04-10")
    fun monthly(vararg amounts: Long) = listOf("2025-02-01", "2025-03-03", "2025-04-02").take(amounts.size)
        .mapIndexed { index, date -> paid(index + 1L, date, amounts[index]) }
    fun dated(vararg dates: String) = dates.mapIndexed { index, date -> paid(index + 1L, date) }
    fun suggest(entries: List<Transaction>, on: LocalDate = today) = suggestRepeats(entries, emptyList(), on)

    val found = suggest(monthly(10_000, 11_000, 10_000)).single()
    check(found.party == "demo landlord" && found.every == Every.MONTH && found.anchor == day("2025-04-02"))
    check(found.paise == 10_000L)
    check(suggest(dated("2025-03-19", "2025-03-26", "2025-04-02")).single().every == Every.WEEK)
    check(suggest(dated("2023-04-01", "2024-04-01", "2025-04-01")).single().every == Every.YEAR)
    check(suggest(monthly(10_000, 10_000)).isEmpty())
    check(suggest(dated("2025-01-01", "2025-02-20", "2025-04-02")).isEmpty())
    check(suggest(dated("2025-04-06", "2025-04-07", "2025-04-08", "2025-04-09")).isEmpty())
    check(suggest(monthly(10_000, 30_000, 10_000)).isEmpty())
    check(suggest(monthly(10_000, 10_000, 10_000), day("2025-06-01")).isEmpty())
    check(suggestRepeats(monthly(10_000, 10_000, 10_000), listOf(rule("2025-01-01")), today).isEmpty())
    check(suggestRepeats(monthly(10_000, 10_000, 10_000), listOf(rule("2025-01-01", active = false)), today).isEmpty())
    val many = (1..4).flatMap { payee ->
        listOf("2025-02-0$payee", "2025-03-0$payee", "2025-04-0$payee").mapIndexed { index, date ->
            paid(payee * 10L + index, date, party = "Demo $payee")
        }
    }
    check(suggest(many).map { it.party } == listOf("demo 4", "demo 3", "demo 2"))
}

private fun exerciseReminders() {
    val rules = listOf(rule("2025-02-05"))
    check(toNotify(rules, emptyList(), day("2025-02-03"), emptySet()).isEmpty())
    val due = toNotify(rules, emptyList(), day("2025-02-04"), emptySet())
    check(due.single().date == day("2025-02-05"))
    check(toNotify(rules, emptyList(), day("2025-02-05"), emptySet()).size == 1)
    val sent = remindersSent(setOf("2025-01-05|demo landlord"), due, day("2025-02-04"))
    check(sent == setOf("2025-02-05|demo landlord"))
    check(toNotify(rules, emptyList(), day("2025-02-05"), sent).isEmpty())
    check(toNotify(rules, emptyList(), day("2025-02-06"), emptySet()).isEmpty())
    check(toNotify(rules, listOf(paid(1, "2025-02-01")), day("2025-02-04"), emptySet()).isEmpty())
    check(nextReminder(LocalDateTime.parse("2025-02-04T08:59")) == LocalDateTime.parse("2025-02-04T09:00"))
    check(nextReminder(LocalDateTime.parse("2025-12-31T09:00")) == LocalDateTime.parse("2026-01-01T09:00"))
}

private fun exerciseRuleStorage(context: Context, name: String) {
    delete(context, name)
    Ledger.forDatabase(context, name).use { ledger ->
        fun rules() = ledger.snapshot.value.recurring
        ledger.saveRecurring(null, "demo landlord", "Rent", 10_000, Every.MONTH, day("2025-01-05"))
        val id = rules().single().id
        ledger.saveRecurring(null, "demo landlord", "Flat", 12_000, Every.MONTH, day("2025-02-05"))
        check(rules() == listOf(RecurringRule(id, "demo landlord", "Flat", 12_000, Every.MONTH, day("2025-02-05"), true)))
        ledger.setRecurringActive(id, false)
        check(!rules().single().active)
        ledger.saveRecurring(null, "demo landlord", "Flat", 12_000, Every.MONTH, day("2025-02-05"))
        check(rules().single().active)
        // A party has one rule, however often it repeats.
        ledger.saveRecurring(id, "demo landlord", "Flat", 12_000, Every.YEAR, day("2025-02-05"))
        check(rules().single().let { it.every == Every.YEAR && it.id == id })
        ledger.saveRecurring(null, "demo gym", "Gym", 500, Every.WEEK, day("2025-02-05"), active = false)
        check(rules().size == 2 && !rules().last().active)
        ledger.deleteRecurring(id)
        check(rules().single().party == "demo gym")
    }
}
