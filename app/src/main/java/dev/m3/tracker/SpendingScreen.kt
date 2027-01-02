package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

internal class MapTile(val left: Float, val top: Float, val width: Float, val height: Float)

/** Squarified treemap: fills the box with one tile per value, areas in proportion. Give values largest first. */
internal fun squarify(values: List<Long>, width: Float, height: Float): List<MapTile> {
    val total = values.sum()
    if (total <= 0) return emptyList()
    val areas = values.map { it.toFloat() / total * width * height }
    val tiles = mutableListOf<MapTile>()
    var left = 0f
    var top = 0f
    var free = width
    var tall = height
    var start = 0
    while (start < areas.size) {
        val side = minOf(free, tall)
        fun worst(end: Int): Float {
            val row = areas.subList(start, end)
            val thickness = row.sum() / side
            return row.maxOf { maxOf(it / thickness / thickness, thickness * thickness / it) }
        }
        var end = start + 1
        while (end < areas.size && worst(end + 1) <= worst(end)) end++
        val thickness = areas.subList(start, end).sum() / side
        var along = 0f
        for (area in areas.subList(start, end)) {
            val length = area / thickness
            tiles += if (free >= tall) MapTile(left, top + along, thickness, length) else MapTile(left + along, top, length, thickness)
            along += length
        }
        if (free >= tall) { left += thickness; free -= thickness } else { top += thickness; tall -= thickness }
        start = end
    }
    return tiles
}

/** Stands for the block of categories too small to label; no category can be called this. */
private const val MORE = "\u0000more"
private const val SHOWN = 5
private const val TREEMAP_HEIGHT = 290

private class Block(val key: String, val paise: Long)

private fun label(name: String): String = when (name) {
    "" -> "No category yet"
    MORE -> "More"
    else -> categoryLabel(name)
}

private fun share(paise: Long, total: Long): String {
    val percent = (paise * 100 + total / 2) / total
    return if (percent == 0L) "under 1%" else "$percent%"
}

/** The Spending view of Insights; [header] is the view chips. */
@Composable
internal fun SpendingContent(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    onMonth: (YearMonth) -> Unit,
    onSort: () -> Unit,
    onOpen: (Transaction) -> Unit,
    onBudgets: () -> Unit,
    header: @Composable () -> Unit,
) {
    val summary = remember(snapshot, month) { summarize(snapshot.transactions, month) }
    val categories = summary.categories
    val budgets = remember(snapshot, month) { budgetStatuses(snapshot, month) }
    val overall = budgets.firstOrNull { it.category.isEmpty() }
    val limits = budgets.filter { it.category.isNotEmpty() }.associateBy { it.category }
    // Budgets with nothing spent against them yet.
    val unspent = budgets.filter { status -> status.category.isNotEmpty() && categories.none { it.name == status.category } }
    val past = month < YearMonth.from(today)
    val review = remember(snapshot) { reviewText(snapshot.transactions) }
    // Kept across months, so the category stays put when a month bar is tapped.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var seeAll by rememberSaveable(month.toString(), picked) { mutableStateOf(false) }
    val selected = picked?.takeIf { key -> key == MORE || categories.any { it.name == key } } ?: categories.firstOrNull()?.name
    val entries = remember(snapshot, month, selected) {
        snapshot.transactions.filter {
            it.details.direction == Direction.EXPENSE && it.details.category.name == selected &&
                YearMonth.from(localDate(it.details.time)) == month
        }
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val chartCategory = selected?.takeUnless { it == MORE }
    val byMonth = remember(snapshot, selected, today) {
        trend(snapshot.transactions, chartCategory, today).points
    }
    val changed = remember(snapshot, month, today) {
        if (month == YearMonth.from(today)) changes(snapshot.transactions, today).orEmpty() else emptyList()
    }
    val insights = remember(snapshot, month, today) { spendingInsights(snapshot, month, today) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val layout = treemap(categories, (maxWidth.value - 40).coerceAtLeast(1f), TREEMAP_HEIGHT.toFloat(), fontScale)
        val folded = layout.folded
        LazyColumn(
            Modifier.fillMaxSize(), listState,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
        ) {
            item(key = "views") { header() }
            item(key = "top") {
                Column {
                    MonthSwitcher(month, today, onMonth)
                    FitText("${inr(summary.spent)} spent", MaterialTheme.typography.headlineLarge.copy(lineHeight = 44.sp))
                    if (categories.isEmpty()) {
                        EmptyNote("Nothing spent in ${monthName(month, today)}.")
                        EmptyTreemap()
                    } else Treemap(layout, selected) { picked = it }
                }
            }
            item(key = "byMonth") {
                CategoryMonths(chartCategory?.let(::label) ?: "Spending", byMonth, month, today, onMonth)
            }
            spendingSections(insights, today, summary.spent, onOpen)
            if (overall != null) item(key = "overallBudget") {
                BudgetBar(overall, past, Modifier.padding(top = 18.dp))
            }
            if (review != null) item(key = "review") {
                ActionStrip(review, "Sort", onSort, Modifier.padding(top = 12.dp))
            }
            if (selected != null) {
                item(key = "selected") {
                    Column(Modifier.padding(top = 16.dp)) {
                        val paise = if (selected == MORE) folded.sumOf { it.paise } else entries.sumOf { it.spent }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(label(selected), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            Text(inr(paise), style = MaterialTheme.typography.titleLarge)
                        }
                        val parts = entries.groupBy { categoryLabel(it.details.category.subcategory) }
                            .mapValues { (_, list) -> list.sumOf { it.spent } }.filterValues { it > 0 }
                            .entries.sortedByDescending { it.value }
                        if (selected != MORE && parts.any { it.key.isNotBlank() }) for ((name, amount) in parts) {
                            Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(12.dp)) {
                                val color = MaterialTheme.colorScheme.onSurfaceVariant
                                Text(name.ifBlank { "No subcategory" }, Modifier.weight(1f), color = color)
                                Text(inr(amount), color = color)
                            }
                        }
                    }
                }
                if (selected == MORE) items(folded, key = { "more:${it.name}" }) {
                    CategoryRow(it, summary.spent, false, { picked = it.name }, limits[it.name], past)
                } else {
                    items(if (seeAll) entries else entries.take(SHOWN), key = { it.id }) { entry ->
                        val date = dayLabel(localDate(entry.details.time), today)
                        val subcategory = categoryLabel(entry.details.category.subcategory)
                        PaymentRow(PaymentLine(entry), snapshot.accounts, { onOpen(entry) },
                            if (subcategory.isBlank()) date else "$date, $subcategory")
                    }
                    if (!seeAll && entries.size > SHOWN) item(key = "seeAll") {
                        TextButton(onClick = { seeAll = true }) { Text("See all ${entries.size}") }
                    }
                }
                item(key = "ranked") {
                    Text("All categories", Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
                }
                items(categories, key = { "rank:${it.name}" }) { category ->
                    CategoryRow(category, summary.spent, category.name == selected, {
                        picked = category.name
                        scope.launch { listState.animateScrollToItem(2) }
                    }, limits[category.name], past)
                }
            } else if (unspent.isNotEmpty()) item(key = "ranked") {
                Text("All categories", Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
            }
            items(unspent, key = { "rank:${it.category}" }) {
                CategoryRow(CategorySpending(it.category, 0, 0), summary.spent, false, onBudgets, it, past)
            }
            if (changed.isNotEmpty()) {
                item(key = "changedTitle") { SectionTitle("What changed") }
                items(changed, key = { "change:${it.category}" }) { ChangeRow(it) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryMonths(
    name: String, points: List<TrendPoint>, month: YearMonth, today: LocalDate, onMonth: (YearMonth) -> Unit,
) {
    val selected = points.indexOfFirst { it.month == month }
    val amount = points.getOrNull(selected)?.let { inr(it.spent) + if (month == YearMonth.from(today)) " so far" else "" }
    Column(Modifier.padding(top = 26.dp)) {
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 32.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("$name by month", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleLarge)
            if (amount != null) Text(amount, Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.titleSmall)
        }
        val spoken = when {
            points.isEmpty() -> "No payments recorded yet."
            amount == null -> "No month selected"
            else -> "${monthName(month, today)}: $amount"
        }
        MonthBars(points, selected, "$name by month", spoken) { onMonth(points[it].month) }
    }
}

@Composable
private fun EmptyTreemap() {
    val tile = Modifier.background(MaterialTheme.ledger.markFaint, RoundedCornerShape(8.dp))
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().height(TREEMAP_HEIGHT.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.weight(1f).height(TREEMAP_HEIGHT.dp).then(tile))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(2) { Box(Modifier.fillMaxWidth().weight(1f).then(tile)) }
        }
    }
}

@Composable
private fun ChangeRow(change: CategoryChange) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryIcon(change.category)
        Text(label(change.category), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Text("${inr(abs(change.difference))} ${if (change.difference > 0) "more" else "less"}",
            style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun CategoryRow(
    category: CategorySpending, total: Long, selected: Boolean, onClick: () -> Unit,
    budget: BudgetStatus? = null, past: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.ledger.accentSoft else Color.Transparent)
            .selectable(selected, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryIcon(category.name)
        Column(Modifier.weight(1f)) {
            Text(label(category.name), style = MaterialTheme.typography.titleSmall)
            if (budget != null) BudgetBar(budget, past)
            else Text("${share(category.paise, total)} of spending", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        Text(inr(category.paise), style = MaterialTheme.typography.titleMedium)
    }
}

private class TreemapLayout(val blocks: List<Block>, val tiles: List<MapTile>, val folded: List<CategorySpending>)

/** Folds the smallest categories into "More" until every block is big enough to label. */
private fun treemap(categories: List<CategorySpending>, width: Float, height: Float, fontScale: Float): TreemapLayout {
    var keep = categories.size
    while (true) {
        val rest = categories.drop(keep)
        val blocks = (categories.take(keep).map { Block(it.name, it.paise) } +
            listOfNotNull(Block(MORE, rest.sumOf { it.paise }).takeIf { rest.isNotEmpty() }))
            .sortedByDescending { it.paise }
        val tiles = squarify(blocks.map { it.paise }, width, height)
        if (keep == 0 || tiles.all { it.width >= 54 * fontScale && it.height >= 52 * fontScale }) {
            return TreemapLayout(blocks, tiles, rest)
        }
        // "More" should never stand for a single category.
        keep = (if (keep == categories.size) keep - 2 else keep - 1).coerceAtLeast(0)
    }
}

/** A picture of the ranked list below it, which is what screen readers get. */
@Composable
private fun Treemap(layout: TreemapLayout, selected: String?, onSelect: (String) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    val colors = MaterialTheme.ledger
    val shape = RoundedCornerShape(8.dp)
    // A selected category may be one of those inside "More".
    val marked = if (layout.blocks.any { it.key == selected }) selected else MORE
    Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(TREEMAP_HEIGHT.dp).clearAndSetSemantics {}) {
        layout.blocks.forEachIndexed { index, block ->
            val tile = layout.tiles[index]
            val small = tile.height < 84 * fontScale || tile.width < 100 * fontScale
            val narrow = tile.width < 68 * fontScale
            Column(
                Modifier.offset(tile.left.dp, tile.top.dp).size(tile.width.dp, tile.height.dp).padding(2.dp).clip(shape)
                    .background(colors.scale[index.coerceAtMost(colors.scale.lastIndex)])
                    .then(if (block.key == marked) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
                    .clickable { onSelect(block.key) }
                    .padding(horizontal = if (narrow) 6.dp else if (small) 8.dp else 11.dp,
                        vertical = if (small) 7.dp else 9.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!small) Icon(categoryIcon(block.key), contentDescription = null,
                        modifier = Modifier.size(22.dp), tint = colors.onAccent)
                    Text(label(block.key), color = colors.onAccent, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = if (small) MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                        else MaterialTheme.typography.titleSmall)
                }
                FitText(inr(block.paise), color = colors.onAccent,
                    style = when {
                        narrow -> MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        small -> MaterialTheme.typography.labelLarge.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        else -> MaterialTheme.typography.headlineSmall
                    })
            }
        }
    }
}
