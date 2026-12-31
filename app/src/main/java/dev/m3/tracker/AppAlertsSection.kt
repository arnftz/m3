package dev.m3.tracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Offers the home screen widget until it has been added. */
@Composable
internal fun WidgetSection() {
    val context = LocalContext.current
    var offer by remember { mutableStateOf(QuickAddWidget.canAdd(context)) }
    LifecycleResumeEffect(context) {
        offer = QuickAddWidget.canAdd(context)
        onPauseOrDispose {}
    }
    if (offer) Column(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
        Text("Quick add", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text("A home screen widget with today’s spending, scan and pay, and an add button.", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton({ QuickAddWidget.add(context) }, Modifier.heightIn(min = 48.dp)) { Text("Add to home screen") }
    }
}

/** Whether Google Pay and Kotak811 notifications are read, and the ones that made no sense. */
@Composable
internal fun AppAlertsSection() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(PaymentAlertListener.isOn(context)) }
    var unread by remember { mutableStateOf(UnreadAlerts.all(context)) }
    var showing by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        on = PaymentAlertListener.isOn(context)
        unread = UnreadAlerts.all(context)
        onPauseOrDispose {}
    }

    Column(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
        Text("App notifications", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text(
            if (on) "M³ records payments from Google Pay and Kotak811 notifications as well as SMS."
            else "Turn this on to record payments from Google Pay and Kotak811 notifications as well as SMS.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Android gives this access for every app at once. M³ ignores all the others.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton({ PaymentAlertListener.openSettings(context) }, Modifier.heightIn(min = 48.dp)) {
            Text(if (on) "Notification access" else "Turn on")
        }
        if (unread.isNotEmpty()) TextButton({ showing = true }, Modifier.heightIn(min = 48.dp)) {
            Text(if (unread.size == 1) "See 1 notification M³ couldn’t read" else "See ${unread.size} notifications M³ couldn’t read")
        }
    }

    if (showing) AlertDialog(
        onDismissRequest = { showing = false },
        title = { Text("Not recorded") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(14.dp)) {
                Text("These mention an amount but didn’t look like a finished payment. They stay on this phone.")
                for (alert in unread) Column {
                    Text("${alert.source.label}, ${paidAt(alert.time)}", style = MaterialTheme.typography.bodySmall)
                    if (alert.title.isNotBlank()) Text(alert.title, style = MaterialTheme.typography.titleSmall)
                    if (alert.body.isNotBlank()) Text(alert.body)
                }
            }
        },
        confirmButton = { TextButton({ showing = false }) { Text("Close") } },
        dismissButton = {
            TextButton({
                UnreadAlerts.clear(context)
                unread = emptyList()
                showing = false
            }) { Text("Clear list") }
        },
    )
}
