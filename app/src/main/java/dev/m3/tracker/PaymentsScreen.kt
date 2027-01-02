package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.sqrt

internal enum class Filter(val label: String) {
    ALL("All"), EXPENSE("Expenses"), INCOME("Income"), TRANSFER("Transfers"), REVIEW("Review"),
    NO_ACCOUNT("No account")
}

@Composable
internal fun PaymentsScreen(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    search: String,
    filter: Filter,
    accountFilter: Long?,
    calendar: Boolean,
    focusSearch: Boolean,
    onMonth: (YearMonth) -> Unit,
    onSearch: (String) -> Unit,
    onFilter: (Filter) -> Unit,
    onAccountFilter: () -> Unit,
    onCalendar: (Boolean) -> Unit,
    onSearchFocused: () -> Unit,
    onOpen: (Transaction) -> Unit,
    onOuting: (Long) -> Unit,
    onGroup: (Transaction) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    // The field must be on screen before it can take focus.
    LaunchedEffect(focusSearch) { if (focusSearch) listState.scrollToItem(0) }
    val query = search.trim()
    // A search, the review queue or the entries without an account must not miss older months.
    val everyMonth = query.isNotEmpty() || filter == Filter.REVIEW || filter == Filter.NO_ACCOUNT
    val showCalendar = calendar && !everyMonth
    val shown = remember(snapshot, month, query, filter, accountFilter) {
        snapshot.transactions.filter { entry ->
            val details = entry.details
            val matchesFilter = when (filter) {
                Filter.ALL -> true
                Filter.EXPENSE -> details.direction == Direction.EXPENSE
                Filter.INCOME -> details.direction == Direction.INCOME
                Filter.TRANSFER -> details.direction == Direction.TRANSFER
                Filter.REVIEW -> entry.needsReview
                Filter.NO_ACCOUNT -> details.accountId == null
            }
            val matchesAccount = accountFilter == null || filter == Filter.NO_ACCOUNT || details.accountId == accountFilter ||
                details.destinationId == accountFilter
            matchesFilter && matchesAccount && (everyMonth || YearMonth.from(localDate(details.time)) == month) &&
                (query.isEmpty() || listOf(details.party, details.note, details.category.label, categoryText(details.category), details.notes)
                    .plus(details.tags).any { it.contains(query, ignoreCase = true) })
        }
    }
    val byDay = remember(shown) { shown.groupBy { localDate(it.details.time) } }
    // A search, a filter or one day of the calendar shows the payments themselves, so what matches is always visible.
    val whole = filter == Filter.ALL && accountFilter == null && !everyMonth && !showCalendar
    val lines = remember(shown, whole) { if (whole) listLines(shown, snapshot) else paymentLines(shown) }
    val linesByDay = remember(lines) { lines.groupBy { localDate(it.time) } }
    var picked by rememberSaveable(month.toString()) { mutableStateOf<Int?>(null) }
    val day = picked ?: if (month == YearMonth.from(today)) today.dayOfMonth
        else byDay.keys.maxOfOrNull { it.dayOfMonth } ?: 1

    LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "top") {
            Column {
                if (everyMonth) Text(
                    (if (query.isEmpty()) "Showing all months, " else "Searching all months, ") +
                        paymentCount(lines.size),
                    Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium,
                ) else MonthSwitcher(month, today, onMonth)
                OutlinedTextField(
                    search, onSearch, Modifier.fillMaxWidth().focusRequester(focus),
                    placeholder = { Text("Search payments") },
                    leadingIcon = { Icon(LedgerIcons.Search, contentDescription = null) },
                    trailingIcon = if (search.isEmpty()) null else {
                        { IconButton(onClick = { onSearch("") }) { Icon(LedgerIcons.Close, "Clear search") } }
                    },
                    singleLine = true, shape = RoundedCornerShape(14.dp),
                )
                LaunchedEffect(focusSearch) {
                    if (focusSearch) {
                        focus.requestFocus()
                        onSearchFocused()
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in Filter.entries) Chip(choice.label, filter == choice) { onFilter(choice) }
                    if (snapshot.accounts.isNotEmpty()) Chip(
                        snapshot.accounts.firstOrNull { it.id == accountFilter }?.name ?: "All accounts",
                        accountFilter != null, onAccountFilter,
                    )
                }
                if (!everyMonth) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("List", !calendar) { onCalendar(false) }
                    Chip("Calendar", calendar) { onCalendar(true) }
                }
            }
        }
        if (showCalendar) {
            item(key = "calendar") {
                Column {
                    Text("${inr(expenseTotal(shown))} spent", Modifier.padding(vertical = 8.dp),
                        style = MaterialTheme.typography.titleLarge)
                    CalendarGrid(month, today, day, byDay.mapKeys { it.key.dayOfMonth }.mapValues { expenseTotal(it.value) }) {
                        picked = it
                    }
                }
            }
            val date = month.atDay(day)
            val entries = byDay[date].orEmpty()
            item(key = "day") {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp), Arrangement.SpaceBetween) {
                    Text(date.format(DateTimeFormatter.ofPattern("EEEE d", Locale.ENGLISH)), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    Text(inr(expenseTotal(entries)), style = MaterialTheme.typography.titleLarge)
                }
                if (entries.isEmpty()) EmptyNote("No payments on this day.")
            }
            items(linesByDay[date].orEmpty(), key = { it.key }) { ListRow(it, snapshot.accounts, onOpen, onOuting, onGroup) }
        } else {
            if (shown.isEmpty()) item(key = "empty") {
                EmptyNote(when {
                    query.isNotEmpty() -> "No matching payments. Try another name or category."
                    filter == Filter.REVIEW -> "Nothing to sort. Every payment has a category and an account."
                    filter == Filter.NO_ACCOUNT -> "Every payment has an account."
                    filter != Filter.ALL || accountFilter != null -> "No payments match these filters in ${monthName(month, today)}."
                    else -> "No payments in ${monthName(month, today)}. Tap the add button to record one."
                })
            }
            for (date in linesByDay.keys) {
                item(key = date.toString()) { DayHeading(dayLabel(date, today), expenseTotal(byDay[date].orEmpty())) }
                items(linesByDay[date].orEmpty(), key = { it.key }) { ListRow(it, snapshot.accounts, onOpen, onOuting, onGroup) }
            }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected, onClick, { Text(label) },
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.ledger.accent, selectedLabelColor = MaterialTheme.ledger.onAccent,
        ),
    )
}

/** Monday first. A day's circle grows with what was spent on it. */
@Composable
private fun CalendarGrid(month: YearMonth, today: LocalDate, selected: Int, spent: Map<Int, Long>, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.ledger
    val scheme = MaterialTheme.colorScheme
    val cellHeight = with(LocalDensity.current) { maxOf(54.dp, 34.sp.toDp()) }
    val most = spent.values.maxOrNull()?.coerceAtLeast(1) ?: 1
    val blanks = month.atDay(1).dayOfWeek.value - 1
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val largest = minOf(maxWidth / 7, cellHeight)
        Column {
            Row(Modifier.clearAndSetSemantics {}) {
                for (name in listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")) Box(Modifier.weight(1f), Alignment.Center) {
                    FitText(name, MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
            for (week in (List(blanks) { 0 } + (1..month.lengthOfMonth())).chunked(7)) Row {
                for (column in 0..6) {
                    val day = week.getOrElse(column) { 0 }
                    if (day == 0) Box(Modifier.weight(1f)) else {
                        val date = month.atDay(day)
                        val paise = spent[day] ?: 0
                        val chosen = day == selected
                        val diameter = when {
                            paise > 0 -> largest * (0.55f + 0.45f * sqrt(paise.toFloat() / most))
                            chosen -> largest * 0.75f
                            else -> largest * 0.55f
                        }
                        val fill = when {
                            chosen -> colors.accent
                            paise > 0 -> colors.scale[2]
                            else -> colors.markFaint
                        }
                        val description = date.format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH)) +
                            when {
                                date > today -> ", upcoming"
                                paise > 0 -> ", ${inr(paise)} spent"
                                else -> ", nothing spent"
                            }
                        Box(
                            Modifier.weight(1f).height(cellHeight)
                                .selectable(chosen, enabled = date <= today, role = Role.Button) { onSelect(day) }
                                .semantics { contentDescription = description },
                            Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(diameter).background(fill, CircleShape)
                                    .then(if (chosen) Modifier.border(3.dp, scheme.onSurface, CircleShape) else Modifier),
                            )
                            Text(
                                day.toString(), Modifier.clearAndSetSemantics {},
                                color = when {
                                    chosen || paise > 0 -> colors.onAccent
                                    date > today -> scheme.onSurfaceVariant
                                    else -> scheme.onSurface
                                },
                                style = if (date > today) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}
