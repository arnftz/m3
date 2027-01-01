package dev.m3.tracker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.toColorInt

class MainActivity : ComponentActivity() {
    /** A budget alert was tapped and Budgets has not been shown for it yet. */
    private var openBudgets by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto("#FFFFFF".toColorInt(), "#161719".toColorInt()))
        val ledger = Ledger.of(this)
        val smsEnabled = checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        // Not again after rotation, or when the app is reopened from Recents with the alert's old intent.
        openBudgets = savedInstanceState == null && intent.action == ACTION_OPEN_BUDGETS &&
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        setContent {
            LedgerTheme { TransactionScreen(ledger, smsEnabled, openBudgets) { openBudgets = false } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_OPEN_BUDGETS) openBudgets = true
    }
}
