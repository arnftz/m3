package dev.m3.tracker

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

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
private const val TREEMAP_HEIGHT = 326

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

@Composable
internal fun SpendingScreen(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    onMonth: (YearMonth) -> Unit,
    onSort: () -> Unit,
    onOpen: (Transaction) -> Unit,
    onBudgets: () -> Unit = {},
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
    var picked by rememberSaveable(month.toString()) { mutableStateOf<String?>(null) }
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
    var trends by rememberSaveable { mutableStateOf(false) }
    if (trends) {
        TrendsContent(snapshot, month, today, onMonth) { trends = false }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val layout = treemap(categories, maxWidth.value - 32, TREEMAP_HEIGHT.toFloat(), fontScale)
        val folded = layout.folded
        LazyColumn(
            Modifier.fillMaxSize(), listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            item(key = "top") {
                Column {
                    TrendsSwitch(false) { trends = it }
                    FitText("${inr(summary.spent)} spent", MaterialTheme.typography.headlineLarge)
                    MonthSwitcher(month, today, onMonth)
                    if (overall != null) BudgetBar(overall, past, Modifier.padding(bottom = 4.dp))
                    if (categories.isEmpty()) EmptyNote(
                        if (month == YearMonth.from(today)) "Nothing spent yet this month. Your categories will show up here after your first payment."
                        else "Nothing spent in ${monthName(month, today)}.",
                    ) else Treemap(layout, selected) { picked = it }
                    TextButton(onClick = onBudgets) { Text(if (budgets.isEmpty()) "Set budgets" else "Edit budgets") }
                    if (review != null) ActionStrip(review, "Sort", onSort, Modifier.padding(top = 12.dp))
                }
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
                        PaymentRow(entry, snapshot.accounts, { onOpen(entry) },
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
                        scope.launch { listState.animateScrollToItem(1) }
                    }, limits[category.name], past)
                }
            } else if (unspent.isNotEmpty()) item(key = "ranked") {
                Text("All categories", Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
            }
            items(unspent, key = { "rank:${it.category}" }) {
                CategoryRow(CategorySpending(it.category, 0, 0), summary.spent, false, onBudgets, it, past)
            }
        }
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
        if (keep == 0 || tiles.all { it.width >= 68 * fontScale && it.height >= 52 * fontScale }) {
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
            val small = tile.height < 100 * fontScale || tile.width < 100 * fontScale
            Column(
                Modifier.offset(tile.left.dp, tile.top.dp).size(tile.width.dp, tile.height.dp).padding(2.dp).clip(shape)
                    .background(colors.scale[index.coerceAtMost(colors.scale.lastIndex)])
                    .then(if (block.key == marked) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
                    .clickable { onSelect(block.key) }.padding(horizontal = if (small) 7.dp else 12.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!small) Icon(categoryIcon(block.key), contentDescription = null, tint = colors.onAccent)
                    Text(label(block.key), color = colors.onAccent, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = if (small) MaterialTheme.typography.labelSmall else MaterialTheme.typography.titleSmall)
                }
                FitText(inr(block.paise), color = colors.onAccent,
                    style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.headlineSmall)
            }
        }
    }
}
