package dev.m3.tracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Not a lazy list: Backup's file pickers must stay alive while another app is in front. */
@Composable
internal fun SettingsScreen(
    ledger: Ledger,
    smsEnabled: Boolean,
    canPopUp: Boolean,
    onBack: () -> Unit,
    onSms: () -> Unit,
    onPopup: () -> Unit,
    onImport: () -> Unit,
    onMessage: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp)) {
        Row(
            Modifier.offset(x = (-12).dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(LedgerIcons.Left, "Back") }
            Text("Settings", Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium.copy(lineHeight = 36.sp, letterSpacing = 0.sp))
        }
        SettingHeading("Recording payments", top = 14.dp)
        SettingRow(LedgerIcons.Payments, "Kotak SMS", "Records UPI payments for you", if (smsEnabled) "On" else "Turn on",
            onClick = onSms)
        AppAlertsSection()
        SettingRow(LedgerIcons.Edit, "Popup after each payment", "Asks for the category", if (canPopUp) "On" else "Allow",
            onClick = onPopup)
        WidgetSection()
        SettingHeading("Your data")
        BackupSection(ledger, onMessage)
        SettingRow(LedgerIcons.Income, "Import history file", "From another money app", onClick = onImport)
    }
}
