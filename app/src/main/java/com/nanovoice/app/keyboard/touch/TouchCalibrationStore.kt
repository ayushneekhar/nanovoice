package com.nanovoice.app.keyboard.touch

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists [AdaptiveTouchCalibrator] state in private SharedPreferences. Writes are skipped
 * when nothing was learned since the last save.
 */
class TouchCalibrationStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Volatile
    private var savedVersion: Long = -1L

    fun loadInto(calibrator: AdaptiveTouchCalibrator) {
        calibrator.restore(prefs.getString(KEY_STATE, null))
        savedVersion = calibrator.version
    }

    fun saveIfChanged(calibrator: AdaptiveTouchCalibrator) {
        val v = calibrator.version
        if (v == savedVersion) return
        prefs.edit().putString(KEY_STATE, calibrator.serialize()).apply()
        savedVersion = v
    }

    companion object {
        private const val PREFS_NAME = "nanovoice_touch_calibration"
        private const val KEY_STATE = "calibration_v1"
    }
}
