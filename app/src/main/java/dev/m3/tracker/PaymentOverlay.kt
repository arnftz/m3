package dev.m3.tracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The payment card as a floating window. Some phones, OxygenOS included, refuse to open an activity from the
 * background even with "display over other apps", but that permission always covers a window like this.
 * Apps such as Google Pay can hide floating windows; this one then appears when they are left.
 */
internal object PaymentOverlay {
    private val main = Handler(Looper.getMainLooper())
    private val queue = mutableStateListOf<PendingPayment>()
    private var window: Window? = null

    /** Call from a background thread. Returns once the window is up, so the receiver can keep the process alive until then. */
    fun show(context: Context, payment: PendingPayment): Boolean {
        val done = CountDownLatch(1)
        var shown = false
        main.post {
            shown = runCatching {
                if (payment !in queue) queue += payment
                val open = window ?: Window(context.applicationContext).also { it.open(); window = it }
                if (open.hasWindowFocus()) PaymentPrompt.dismiss(context, payment.key)
                open.post { done.countDown() }
            }.onFailure { queue.remove(payment) }.isSuccess
            if (!shown) done.countDown()
        }
        done.await(4, TimeUnit.SECONDS)
        return shown
    }

    /** Must be called on the main thread. */
    fun remove(payment: PendingPayment) {
        if (queue.remove(payment)) closeSoon()
    }

    /** Waits for the current tap or frame to finish. A payment that arrives meanwhile keeps the window open. */
    private fun closeSoon() {
        main.post {
            if (queue.isEmpty()) {
                window?.close()
                window = null
            }
        }
    }

    private fun windowContext(app: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return app
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return app.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    }

    @SuppressLint("ViewConstructor")
    private class Window(app: Context) : FrameLayout(windowContext(app)), SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        private val manager = context.getSystemService(WindowManager::class.java)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry get() = saved.savedStateRegistry
        override val onBackPressedDispatcher = OnBackPressedDispatcher(null)

        fun open() {
            saved.performRestore(null)
            setViewTreeLifecycleOwner(this)
            setViewTreeSavedStateRegistryOwner(this)
            setViewTreeOnBackPressedDispatcherOwner(this)
            val ledger = Ledger.of(context)
            addView(ComposeView(context).apply {
                setContent { LedgerTheme { PaymentQueue(queue, ledger, onEmpty = ::closeSoon) } }
            })
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            params.title = "M³ payment"
            params.dimAmount = 0.45f
            @Suppress("DEPRECATION")
            params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) params.fitInsetsTypes = 0
            registry.currentState = Lifecycle.State.RESUMED
            manager.addView(this, params)
        }

        fun close() {
            registry.currentState = Lifecycle.State.DESTROYED
            if (isAttachedToWindow) manager.removeViewImmediate(this)
        }

        // Focus means the card is really in front, so the backup notification is no longer needed.
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) queue.forEach { PaymentPrompt.dismiss(context, it.key) }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
            return true
        }
    }
}
