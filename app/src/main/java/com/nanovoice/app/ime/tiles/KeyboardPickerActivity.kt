package com.nanovoice.app.ime.tiles

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputMethodManager

/**
 * Tiny transparent, no-history trampoline activity launched by [SwitchKeyboardTileService]
 * after collapsing the Quick Settings shade.
 *
 * Waits until the window gains focus (plus a short delay so Android's shade collapse finishes),
 * invokes [InputMethodManager.showInputMethodPicker], and finishes cleanly as soon as the
 * picker closes or the activity loses foreground state.
 */
class KeyboardPickerActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pickerScheduled = false
    private var pickerInvoked = false
    private var lostFocusForPicker = false

    private val showPickerRunnable = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        pickerInvoked = true
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (imm != null) {
            runCatching { imm.showInputMethodPicker() }
                .onFailure { finishSilently() }
        } else {
            finishSilently()
        }
    }

    private val safetyFinishRunnable = Runnable {
        finishSilently()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainHandler.postDelayed(safetyFinishRunnable, SAFETY_FINISH_TIMEOUT_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            if (!pickerScheduled) {
                pickerScheduled = true
                mainHandler.postDelayed(showPickerRunnable, PICKER_LAUNCH_DELAY_MS)
            } else if (pickerInvoked && lostFocusForPicker) {
                // Focus returned after the system IME picker dialog was dismissed.
                SwitchKeyboardTileService.requestTileUpdate(this)
                finishSilently()
            }
        } else if (pickerInvoked) {
            // The system IME picker dialog has taken window focus.
            lostFocusForPicker = true
        }
    }

    override fun onPause() {
        super.onPause()
        if (pickerInvoked && !hasWindowFocus()) {
            // Another app or system surface took over; don't linger.
            mainHandler.removeCallbacks(showPickerRunnable)
        }
    }

    override fun onStop() {
        super.onStop()
        SwitchKeyboardTileService.requestTileUpdate(this)
        finishSilently()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(showPickerRunnable)
        mainHandler.removeCallbacks(safetyFinishRunnable)
        super.onDestroy()
    }

    private fun finishSilently() {
        mainHandler.removeCallbacks(showPickerRunnable)
        mainHandler.removeCallbacks(safetyFinishRunnable)
        if (!isFinishing && !isDestroyed) {
            finish()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }

    companion object {
        private const val PICKER_LAUNCH_DELAY_MS = 120L
        private const val SAFETY_FINISH_TIMEOUT_MS = 12_000L
    }
}
