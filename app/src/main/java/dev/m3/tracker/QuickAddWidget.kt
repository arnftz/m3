package dev.m3.tracker

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.math.BigDecimal
import java.time.LocalDate

/** Today's spending with scan and add buttons. Narrower, it drops the scan button; very small, it is only the add button. */
class QuickAddWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        PaymentInbox.worker.execute {
            try {
                runCatching { draw(context, manager, ids) }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private fun ids(context: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(context, QuickAddWidget::class.java))

        /** Call after the ledger changes. Does nothing while no widget is on the home screen. */
        internal fun refresh(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app) ?: return
            if (ids(app, manager).isEmpty()) return
            PaymentInbox.worker.execute { runCatching { draw(app, manager, ids(app, manager)) } }
        }

        internal fun canAdd(context: Context): Boolean =
            AppWidgetManager.getInstance(context)?.let { it.isRequestPinAppWidgetSupported && ids(context, it).isEmpty() } == true

        /** Android asks the owner before anything is placed. */
        internal fun add(context: Context) {
            AppWidgetManager.getInstance(context)
                .requestPinAppWidget(ComponentName(context, QuickAddWidget::class.java), null, null)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val ledger = Ledger.of(context)
            ledger.ensureLoaded()
            val today = LocalDate.now()
            val spent = ledger.snapshot.value.transactions
                .filter { it.details.direction == Direction.EXPENSE && localDate(it.details.time) == today }
                .sumOf { it.details.paise }
            val views = views(context, spent)
            for (id in ids) manager.updateAppWidget(id, views)
        }

        internal fun views(context: Context, spentToday: Long): RemoteViews {
            val wide = wide(context, spentToday)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return wide
            return RemoteViews(mapOf(SizeF(40f, 40f) to small(context), SizeF(170f, 40f) to wide(context, spentToday, scan = false), SizeF(235f, 40f) to wide))
        }

        internal fun wide(context: Context, spentToday: Long, scan: Boolean = true) = RemoteViews(context.packageName, R.layout.widget_quick_add).apply {
            setTextViewText(R.id.widget_amount, formatInr(BigDecimal.valueOf(spentToday, 2)))
            setViewVisibility(R.id.widget_scan, if (scan) View.VISIBLE else View.GONE)
            setOnClickPendingIntent(R.id.widget_scan, open(context, ScanActivity::class.java))
            setOnClickPendingIntent(R.id.widget_root, open(context, MainActivity::class.java))
            setOnClickPendingIntent(R.id.widget_add, open(context, QuickAddActivity::class.java))
        }

        internal fun small(context: Context) = RemoteViews(context.packageName, R.layout.widget_quick_add_small).apply {
            setOnClickPendingIntent(R.id.widget_add, open(context, QuickAddActivity::class.java))
        }

        private fun open(context: Context, screen: Class<*>): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
