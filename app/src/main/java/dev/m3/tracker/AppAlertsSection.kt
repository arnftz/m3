package dev.m3.tracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect

/** One line of Settings: an icon, what it is, and what can be done. The whole row is the button. */
@Composable
internal fun SettingRow(
    icon: ImageVector, title: String, detail: String, action: String? = null, enabled: Boolean = true, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 72.dp)
            .padding(vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp))
        }
        if (action != null) Text(action, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        else Icon(LedgerIcons.Right, contentDescription = null, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SettingHeading(text: String, top: Dp = 26.dp) {
    Text(text, Modifier.padding(top = top).heightIn(min = 32.dp).wrapContentHeight().semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
}

/** Offers the home screen widget until it has been added. */
@Composable
internal fun WidgetSection() {
    val context = LocalContext.current
    var offer by remember { mutableStateOf(QuickAddWidget.canAdd(context)) }
    LifecycleResumeEffect(context) {
        offer = QuickAddWidget.canAdd(context)
        onPauseOrDispose {}
    }
    if (offer) Column {
        SettingHeading("Home screen")
        SettingRow(LedgerIcons.Widget, "Quick add widget", "Today’s spending, scan and add", "Add") {
            QuickAddWidget.add(context)
        }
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

    Column {
        SettingRow(
            LedgerIcons.Bell, "Payment app alerts",
            if (on) "Google Pay and Kotak811"
            else "Google Pay and Kotak811 only",
            if (on) "On" else "Turn on",
        ) { PaymentAlertListener.openSettings(context) }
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
