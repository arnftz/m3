package dev.m3.tracker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal enum class BudgetLevel { NONE, NEAR, OVER }

/** One month's spending against a limit. A blank [category] is all spending. */
internal data class BudgetStatus(val category: String, val limit: Long, val spent: Long) {
    val left: Long get() = limit - spent
    val level: BudgetLevel
        get() = when {
            spent > limit -> BudgetLevel.OVER
            // At least 80%, without rounding.
            spent * 5 >= limit * 4 -> BudgetLevel.NEAR
            else -> BudgetLevel.NONE
        }
    val used: Double get() = spent.toDouble() / limit
    /** How much of the bar to fill. */
    val share: Float get() = used.coerceIn(0.0, 1.0).toFloat()
    val label: String get() = if (category.isBlank()) "All spending" else categoryLabel(category)
}

/** All spending first, then the limits that are most used up. */
internal fun budgetStatuses(snapshot: LedgerSnapshot, month: YearMonth): List<BudgetStatus> {
    if (snapshot.budgets.isEmpty()) return emptyList()
    val summary = summarize(snapshot.transactions, month)
    val spent = summary.categories.associate { it.name to it.paise }
    return snapshot.budgets.map { (name, limit) ->
        BudgetStatus(name, limit, if (name.isEmpty()) summary.spent else spent[name] ?: 0)
    }.sortedWith(compareBy<BudgetStatus> { it.category.isNotEmpty() }.thenByDescending { it.used }.thenBy { it.category })
}

/**
 * The average of up to three full months before [today] that M³ tracked from the 1st. Null if there is no such
 * month. A blank [category] is all spending.
 */
internal fun usualSpending(transactions: List<Transaction>, category: String, today: LocalDate): Long? {
    val first = transactions.minOfOrNull { it.details.time }?.let(::localDate) ?: return null
    val start = YearMonth.from(first).let { if (first.dayOfMonth == 1) it else it.plusMonths(1) }
    val months = (1L..3L).map { YearMonth.from(today).minusMonths(it) }.filter { it >= start }
    if (months.isEmpty()) return null
    return months.sumOf { month ->
        val summary = summarize(transactions, month)
        if (category.isEmpty()) summary.spent else summary.categories.firstOrNull { it.name == category }?.paise ?: 0
    } / months.size
}

/** Every expense category's stored name: those with a budget, those spent on and those offered. */
internal fun expenseCategoryNames(snapshot: LedgerSnapshot): List<String> {
    val used = snapshot.transactions.filter { it.details.direction == Direction.EXPENSE }.map { it.details.category.name }
    val offered = snapshot.options[Direction.EXPENSE].orEmpty().map { it.name }
    return (snapshot.budgets.keys + used + offered).filter(String::isNotBlank).distinct()
}

/**
 * What is left spread over the days from [today] to the end of [month], today included, in whole rupees rounded down.
 * Null for another month or once the limit is passed.
 */
internal fun dailyAllowance(left: Long, month: YearMonth, today: LocalDate): Long? =
    if (month != YearMonth.from(today) || left < 0) null
    else left / (month.lengthOfMonth() - today.dayOfMonth + 1) / 100 * 100

/** The words under a category's bar. */
internal fun budgetPace(status: BudgetStatus, month: YearMonth, today: LocalDate): String {
    if (status.left < 0) return "${inr(-status.left)} over"
    val daily = dailyAllowance(status.left, month, today) ?: return "${inr(status.left)} under"
    return if (today.dayOfMonth == month.lengthOfMonth()) "${inr(status.left)} left for today"
        else "${inr(status.left)} left, ${inr(daily)} a day"
}

/** The day M³'s records begin, when that is partway through [month]; otherwise null. */
internal fun countedFrom(transactions: List<Transaction>, month: YearMonth): LocalDate? =
    transactions.minOfOrNull { it.details.time }?.let(::localDate)
        ?.takeIf { YearMonth.from(it) == month && it.dayOfMonth > 1 }

internal fun budgetText(status: BudgetStatus, past: Boolean = false): String =
    if (status.level == BudgetLevel.OVER) "${inr(-status.left)} over ${inr(status.limit)}"
    else "${inr(status.left)} ${if (past) "under" else "left of"} ${inr(status.limit)}"

/** One line about the worst limit that is close or passed; null when all are fine. */
internal fun budgetWarning(statuses: List<BudgetStatus>): String? {
    val warned = statuses.filter { it.level != BudgetLevel.NONE }
    val worst = warned.maxByOrNull { it.used } ?: return null
    val line = if (worst.level == BudgetLevel.OVER) "${worst.label} is ${inr(-worst.left)} over"
        else "${worst.label}: ${budgetText(worst)}"
    return if (warned.size == 1) line else "$line, and ${warned.size - 1} more"
}

/** The words beside it say the same, so colour is never the only signal. */
@Composable
internal fun BudgetBar(status: BudgetStatus, past: Boolean, modifier: Modifier = Modifier) {
    val over = status.level == BudgetLevel.OVER
    val shape = RoundedCornerShape(3.dp)
    Column(modifier.fillMaxWidth()) {
        Box(Modifier.padding(vertical = 3.dp).fillMaxWidth().height(6.dp).clip(shape).background(MaterialTheme.ledger.markFaint)) {
            Box(Modifier.fillMaxWidth(status.share).fillMaxHeight().clip(shape)
                .background(if (over) MaterialTheme.colorScheme.error else MaterialTheme.ledger.accent))
        }
        Text(budgetText(status, past), style = MaterialTheme.typography.bodySmall,
            color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun BudgetWarning(text: String, over: Boolean, onClick: () -> Unit) {
    val color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = color, style = MaterialTheme.typography.labelLarge)
        Icon(LedgerIcons.Right, contentDescription = null, tint = color)
    }
}

private val dayAndMonth = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)

/** Pace bars for the selected month. [onEdit] takes null to create a budget. */
@Composable
internal fun BudgetsContent(
    snapshot: LedgerSnapshot, month: YearMonth, today: LocalDate, onMonth: (YearMonth) -> Unit,
    onEdit: (String?) -> Unit, header: @Composable () -> Unit,
) {
    val statuses = remember(snapshot, month) { budgetStatuses(snapshot, month) }
    val overall = statuses.firstOrNull { it.category.isEmpty() }
    val limits = statuses.filter { it.category.isNotEmpty() }
    val current = month == YearMonth.from(today)
    val mark = if (current) today.dayOfMonth.toFloat() / month.lengthOfMonth() else null
    val from = remember(snapshot, month) { countedFrom(snapshot.transactions, month) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val caption = MaterialTheme.typography.labelMedium

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp)) {
        item(key = "header") { header() }
        item(key = "month") { MonthSwitcher(month, today, onMonth) }
        if (statuses.isEmpty()) item(key = "none") {
            EmptyNote("Set a monthly limit for all spending or for any category. " +
                "M³ tells you when you are close to it and when you are over.")
        }
        if (overall == null) item(key = "overallPlaceholder") {
            Column(Modifier.padding(top = 12.dp)) {
                Text("All spending", style = MaterialTheme.typography.titleLarge)
                PaceBar(null, null, 16.dp, "No overall budget set.")
            }
        }
        if (overall != null) item(key = "overall") {
            Column {
                Headline(overall, month, today)
                Column(
                    Modifier.padding(top = 20.dp).fillMaxWidth().clickable(onClickLabel = "Change budget") { onEdit("") },
                ) {
                    val used = "${(overall.used * 100).roundToInt()}% used" +
                        if (mark == null) "" else ", ${(mark * 100).roundToInt()}% of the month gone"
                    AmountLine(overall)
                    PaceBar(overall, mark, 16.dp, used)
                    Text(used, Modifier.padding(top = 4.dp), color = muted, style = caption)
                    if (from != null) CountedFrom(from)
                    if (mark != null) TodayKey()
                }
                val sum = limits.sumOf { it.limit }
                if (sum > overall.limit) Text(
                    "Category limits add up to ${inr(sum)}, more than the ${inr(overall.limit)} for all spending.",
                    color = muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "heading") {
            Column(Modifier.padding(top = 26.dp)) {
                Text("By category", Modifier.heightIn(min = 32.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                if (limits.isEmpty()) {
                    PaceBar(null, null, 10.dp, "No category budgets set.")
                } else {
                    if (overall == null && from != null) CountedFrom(from)
                    if (overall == null && mark != null) TodayKey()
                }
            }
        }
        items(limits, key = { "budget:${it.category}" }) { status ->
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = "Change budget") { onEdit(status.category) }
                    .heightIn(min = 48.dp).padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CategoryIcon(status.category)
                Column(Modifier.weight(1f)) {
                    val pace = budgetPace(status, month, today)
                    AmountLine(status)
                    PaceBar(status, mark, 10.dp, pace + if (mark == null) "" else ", the mark is today")
                    Text(pace, Modifier.padding(top = 3.dp), style = caption,
                        color = if (status.level == BudgetLevel.OVER) MaterialTheme.colorScheme.error else muted)
                }
            }
        }
        item(key = "add") {
            AccentButton("Add budget", { onEdit(null) }, Modifier.padding(top = 14.dp).fillMaxWidth().heightIn(min = 54.dp))
        }
    }
}

/** Says what the tick on every bar means. */
@Composable
private fun TodayKey() {
    Row(
        Modifier.padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(3.dp, 16.dp).background(MaterialTheme.colorScheme.onSurface, RoundedCornerShape(2.dp)))
        Text("marks today", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}

/** The one thing to know about all spending: what can be spent a day, or how the month ended. */
@Composable
private fun Headline(status: BudgetStatus, month: YearMonth, today: LocalDate) {
    val daily = dailyAllowance(status.left, month, today)
    val lastDay = today.dayOfMonth == month.lengthOfMonth()
    val name = month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    val (big, small) = when {
        status.left < 0 -> "${inr(-status.left)} over" to "your budget for $name"
        daily == null -> "${inr(status.left)} under" to "your budget for $name"
        lastDay -> inr(status.left) to "left for today"
        else -> "${inr(daily)} a day" to "is safe to spend until ${month.atEndOfMonth().format(dayAndMonth)}"
    }
    FitText(big, MaterialTheme.typography.displaySmall.copy(lineHeight = 56.sp),
        color = if (status.left < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    Text(small, Modifier.padding(top = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp))
}

@Composable
private fun CountedFrom(date: LocalDate) {
    Text("counted from ${date.format(dayAndMonth)}", color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmountLine(status: BudgetStatus) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(status.label, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge)
        Text(
            buildAnnotatedString {
                append(inr(status.spent))
                withStyle(SpanStyle(color = muted, fontWeight = FontWeight.Normal)) { append(" of ${inr(status.limit)}") }
            },
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** A bar with a tick for today, set off by a gap so that it shows on both the filled and the empty part. */
@Composable
private fun PaceBar(status: BudgetStatus?, mark: Float?, thickness: Dp, description: String) {
    val track = MaterialTheme.ledger.markFaint
    val fill = if (status?.level == BudgetLevel.OVER) MaterialTheme.colorScheme.error else MaterialTheme.ledger.accent
    val tick = MaterialTheme.colorScheme.onSurface
    val gap = MaterialTheme.colorScheme.surface
    Canvas(
        Modifier.padding(top = 6.dp).fillMaxWidth().height(thickness + 8.dp)
            .semantics { contentDescription = description },
    ) {
        val top = 4.dp.toPx()
        val bar = thickness.toPx()
        val corner = CornerRadius(5.dp.toPx())
        drawRoundRect(track, Offset(0f, top), Size(size.width, bar), corner)
        if (status != null && status.share > 0) {
            drawRoundRect(fill, Offset(0f, top), Size(size.width * status.share, bar), corner)
        }
        if (mark != null) {
            val width = 3.dp.toPx()
            val edge = 2.dp.toPx()
            val x = (size.width * mark - width / 2).coerceIn(0f, size.width - width)
            drawRect(gap, Offset(x - edge, 0f), Size(width + 2 * edge, size.height))
            drawRoundRect(tick, Offset(x, 0f), Size(width, size.height), CornerRadius(width / 2))
        }
    }
}

private const val NEW_CATEGORY = "\u0001new"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BudgetEditor(
    snapshot: LedgerSnapshot, today: LocalDate, editing: String?,
    onEdit: (String?) -> Unit, onBack: () -> Unit, onSave: (String, Long) -> Unit, onRemove: (String) -> Unit,
) = key(editing) {
    val names = remember(snapshot) { expenseCategoryNames(snapshot) }
    var choice by rememberSaveable { mutableStateOf(editing ?: NEW_CATEGORY) }
    var typed by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable {
        mutableStateOf(snapshot.budgets[editing]?.let { inr(it).removePrefix("₹") }.orEmpty())
    }
    val adding = editing == null
    val new = choice == NEW_CATEGORY
    val category = if (!new) choice else if (typed.isBlank()) null else storedName(names, typed)
    val existing = new && category != null && category in names
    val error = when {
        !new -> null
        typed.isNotEmpty() && typed.isBlank() -> "Enter a category name."
        category != null && category in snapshot.budgets ->
            "${categoryLabel(category)} already has a budget. Tap it below to change it."
        else -> null
    }
    val paise = parsePaise(amount.removePrefix("₹"))
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val detail = MaterialTheme.typography.bodySmall.copy(fontSize = 15.sp)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
    ) {
        Row(
            Modifier.offset(x = (-12).dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(LedgerIcons.Left, "Back") }
            Text(if (adding) "Add budget" else "Change budget", Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium.copy(lineHeight = 36.sp))
        }
        if (adding) {
            Text("For", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.labelLarge)
            val budgeted = snapshot.budgets.keys.map { categoryLabel(it).lowercase() }.toSet()
            val free = names.distinctBy { categoryLabel(it).lowercase() }
                .filter { categoryLabel(it).lowercase() !in budgeted }
            val choices = listOf(NEW_CATEGORY) + listOfNotNull("".takeIf { it !in snapshot.budgets }) + free
            FlowRow(
                Modifier.padding(top = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (name in choices) {
                    val label = when (name) {
                        NEW_CATEGORY -> "New category"
                        "" -> "All spending"
                        else -> categoryLabel(name)
                    }
                    BudgetChoice(label, name == choice) { choice = name }
                }
            }
        } else Text(if (choice.isEmpty()) "All spending" else categoryLabel(choice),
            Modifier.padding(top = 18.dp), style = MaterialTheme.typography.titleMedium)
        if (new) {
            BudgetField("Category name", typed, { typed = it }, invalid = error != null)
            Text(
                error ?: if (existing) "Uses your category ${categoryLabel(category.orEmpty())}"
                    else "It will also show up when you sort payments.",
                Modifier.padding(top = 8.dp),
                color = if (error != null) MaterialTheme.colorScheme.error else muted, style = detail,
            )
        }
        val invalidAmount = amount.isNotBlank() && paise == null
        BudgetField("Limit each month", amount, { amount = it }, money = true, invalid = invalidAmount)
        if (invalidAmount) Text("Enter an amount above zero, like 4000.", Modifier.padding(top = 8.dp),
            color = MaterialTheme.colorScheme.error, style = detail)
        val usual = category?.let { usualSpending(snapshot.transactions, it, today) }?.let(::rough) ?: 0
        if (usual > 0) Text("Usually about ${inr(usual)}", Modifier.padding(top = 8.dp), color = muted, style = detail)
        val days = today.lengthOfMonth()
        val daily = (paise ?: 0) / days / 100 * 100
        if (daily > 0) Text("That is about ${inr(daily)} a day in a $days-day month.", Modifier.padding(top = 8.dp),
            color = muted, style = detail)
        AccentButton(
            if (adding) "Add budget" else "Save budget",
            { if (category != null && paise != null) onSave(category, paise) },
            Modifier.padding(top = 26.dp).fillMaxWidth().heightIn(min = 54.dp),
            category != null && paise != null && error == null,
        )
        if (!adding) TextButton(onClick = { onRemove(choice) }, Modifier.heightIn(min = 48.dp)) { Text("Remove budget") }
        else if (snapshot.budgets.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(top = 30.dp))
            Column(Modifier.padding(top = 18.dp)) {
                Text("Already have a budget", Modifier.heightIn(min = 32.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                Text("Tap one to change or remove it.", color = muted, style = detail)
                for ((name, limit) in snapshot.budgets.entries.sortedByDescending { it.value }) Row(
                    Modifier.fillMaxWidth().clickable { onEdit(name) }.heightIn(min = 58.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    CategoryIcon(name)
                    Text(if (name.isEmpty()) "All spending" else categoryLabel(name), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall)
                    Text(inr(limit), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun BudgetChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val scheme = MaterialTheme.colorScheme
    val colors = MaterialTheme.ledger
    val fill = if (selected) colors.accent else scheme.surface
    Box(Modifier.clip(shape).background(fill).border(1.dp, if (selected) fill else scheme.outline, shape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).heightIn(min = 44.dp)
        .padding(horizontal = 16.dp, vertical = 8.dp), Alignment.Center) {
        Text(label, color = if (selected) colors.onAccent else scheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp))
    }
}

@Composable
private fun BudgetField(
    label: String, value: String, onChange: (String) -> Unit, money: Boolean = false, invalid: Boolean = false,
) {
    Text(label, Modifier.padding(top = 18.dp).clearAndSetSemantics {},
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium)
    OutlinedTextField(
        value, onChange, Modifier.padding(top = 6.dp).fillMaxWidth().heightIn(min = 58.dp)
            .onFocusChanged {
                if (money && !it.isFocused) {
                    parsePaise(value.removePrefix("₹"))?.let { paise ->
                        val formatted = inr(paise).removePrefix("₹")
                        if (value != formatted) onChange(formatted)
                    }
                }
            }
            .semantics { contentDescription = label },
        textStyle = MaterialTheme.typography.titleLarge, singleLine = true, shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(keyboardType = if (money) KeyboardType.Decimal else KeyboardType.Text),
        prefix = if (money) { { Text("₹", style = MaterialTheme.typography.titleLarge) } } else null,
        isError = invalid,
    )
}
