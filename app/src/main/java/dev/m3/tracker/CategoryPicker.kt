package dev.m3.tracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp

/** Category chips, most likely first, with the chosen category's subcategories underneath. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryPicker(ranking: CategoryRanking, selected: Category, onSelect: (Category) -> Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val names = (ranking.names + selected.name).filter(String::isNotBlank).distinctBy { it.lowercase() }
    val subcategories = (ranking.subcategories(selected.name) + selected.subcategory)
        .filter(String::isNotBlank).distinctBy { it.lowercase() }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Category", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            for (name in names) FilterChip(
                selected = name.equals(selected.name, ignoreCase = true),
                onClick = { onSelect(ranking.bestIn(name)) },
                label = { Text(name) },
            )
            AssistChip(onClick = { adding = true }, label = { Text("+ New") })
        }
        if (subcategories.isNotEmpty()) {
            Text("Subcategory", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (subcategory in subcategories) {
                    val chosen = subcategory.equals(selected.subcategory, ignoreCase = true)
                    FilterChip(
                        selected = chosen,
                        onClick = { onSelect(Category(selected.name, if (chosen) "" else subcategory)) },
                        label = { Text(subcategory) },
                    )
                }
            }
        }
    }
    if (adding) NewCategoryDialog(selected.name, onDismiss = { adding = false }) { adding = false; onSelect(it) }
}

@Composable
private fun NewCategoryDialog(current: String, onDismiss: () -> Unit, onAdd: (Category) -> Unit) {
    var name by rememberSaveable { mutableStateOf(current) }
    var subcategory by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New category") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LedgerField("Category", name, { name = it })
                LedgerField("Subcategory (optional)", subcategory, { subcategory = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(Category(name.trim(), subcategory.trim())) }, enabled = name.isNotBlank()) { Text("Use") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
