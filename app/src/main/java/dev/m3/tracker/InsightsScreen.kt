package dev.m3.tracker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth

internal enum class InsightView(val label: String) { CASH_FLOW("Cash flow"), SPENDING("Spending"), BUDGETS("Budgets") }

/** Three views of one shared month. Each is its own list with the chips on top, and keeps its own state. */
@Composable
internal fun InsightsScreen(
    snapshot: LedgerSnapshot,
    month: YearMonth,
    today: LocalDate,
    view: InsightView,
    onView: (InsightView) -> Unit,
    onMonth: (YearMonth) -> Unit,
    onSort: () -> Unit,
    onOpen: (Transaction) -> Unit,
    onEditBudget: (String?) -> Unit,
) {
    val views = rememberSaveableStateHolder()
    val chips: @Composable () -> Unit = { ViewChips(view, onView) }
    views.SaveableStateProvider(view.name) {
        when (view) {
            InsightView.CASH_FLOW -> CashFlowContent(snapshot, month, today, onMonth, chips)
            InsightView.SPENDING -> SpendingContent(snapshot, month, today, onMonth, onSort, onOpen,
                { onView(InsightView.BUDGETS) }, chips)
            InsightView.BUDGETS -> BudgetsContent(snapshot, month, today, onMonth, onEditBudget, chips)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewChips(view: InsightView, onView: (InsightView) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ledger = MaterialTheme.ledger
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (option in InsightView.entries) {
            val selected = option == view
            Surface(
                Modifier.clip(CircleShape).selectable(selected, role = Role.Tab) { onView(option) },
                shape = CircleShape, color = if (selected) ledger.accent else colors.surface,
                contentColor = if (selected) ledger.onAccent else colors.onSurfaceVariant,
                border = BorderStroke(1.dp, if (selected) ledger.accent else colors.outline),
            ) {
                Box(Modifier.heightIn(min = 44.dp).padding(horizontal = 17.dp, vertical = 8.dp), Alignment.Center) {
                    Text(option.label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp))
                }
            }
        }
    }
}
