package com.nanovoice.app.ime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.nanovoice.app.MainActivity
import com.nanovoice.app.NanoVoiceApp
import com.nanovoice.app.R
import com.nanovoice.app.asr.EngineState
import com.nanovoice.app.audio.AudioRecorder
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.TranscriptMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Super-lightweight dark OLED voice dictation IME (InputMethodService).
 * Features live waveform, tap-to-record/stop mic, Clean/Verbatim quick pill,
 * hold-to-repeat Backspace, smart Enter, keyboard switcher, and automatic switch-back.
 */
class NanoVoiceImeService : InputMethodService() {

    private val app: NanoVoiceApp get() = application as NanoVoiceApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recorder = AudioRecorder()

    private var uiStateJob: Job? = null
    private var transcribeJob: Job? = null
    private var isProcessing = false

    // Views
    private var modePill: TextView? = null
    private var langPill: TextView? = null
    private var statusText: TextView? = null
    private var cancelBtn: ImageButton? = null
    private var waveformView: WaveformView? = null
    private var micButton: FrameLayout? = null
    private var micIcon: ImageView? = null
    private var processingSpinner: ProgressBar? = null

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            performBackspace()
            mainHandler.postDelayed(this, 65L)
        }
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_BG)
            setPadding(dp(16), dp(12), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // Top row: Clean/Verbatim pill + Language pill + spacer + Cancel button
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val modeBtn = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_ACCENT)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillDrawable(COLOR_SURFACE, COLOR_ACCENT_STROKE)
            setOnClickListener {
                val next = app.settingsRepository.toggleTranscriptMode()
                updateModePill(next)
            }
        }
        modePill = modeBtn
        topBar.addView(modeBtn)

        val langBtn = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_TEXT_SECONDARY)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = pillDrawable(COLOR_SURFACE, COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
            setOnClickListener {
                // Open NanoVoice settings to change language or inspect model
                openMainApp()
            }
        }
        langPill = langBtn
        topBar.addView(langBtn)

        // Spacer
        topBar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        val cancel = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = "Cancel recording"
            background = circleDrawable(COLOR_SURFACE)
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { cancelRecording() }
        }
        cancelBtn = cancel
        topBar.addView(cancel)

        root.addView(topBar)

        // Status label
        val status = TextView(this).apply {
            text = "Tap mic to dictate"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(COLOR_TEXT_SECONDARY)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(4)
            }
        }
        statusText = status
        root.addView(status)

        // Live waveform visualizer
        val wave = WaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
        }
        waveformView = wave
        root.addView(wave)

        // Bottom control row: Keyboard switch | Mic (center) | Backspace + Enter
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val switchBtn = createActionKey(R.drawable.ic_keyboard_switch, "Switch keyboard") {
            switchBackToPreviousKeyboard(fallbackPicker = true)
        }
        bottomBar.addView(switchBtn)

        // Left spacer
        bottomBar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        // Center Mic / Stop button + spinner
        val micContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68))
            background = circleDrawable(COLOR_ACCENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { onMicPressed() }
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
        }
        val spinner = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(COLOR_ACCENT)
            layoutParams = FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER)
        }
        micContainer.addView(icon)
        micContainer.addView(spinner)
        micButton = micContainer
        micIcon = icon
        processingSpinner = spinner
        bottomBar.addView(micContainer)

        // Right spacer
        bottomBar.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        // Backspace (hold-to-repeat)
        val backspaceBtn = createActionKey(R.drawable.ic_backspace, "Backspace") { }
        backspaceBtn.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    performBackspace()
                    mainHandler.postDelayed(backspaceRepeatRunnable, 380L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    mainHandler.removeCallbacks(backspaceRepeatRunnable)
                    true
                }
                else -> false
            }
        }
        bottomBar.addView(backspaceBtn)

        // Enter / IME action key
        val enterBtn = createActionKey(R.drawable.ic_return, "Enter") {
            performEnterAction()
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8)
        }
        bottomBar.addView(enterBtn)

        root.addView(bottomBar)

        bindObservers()
        refreshStaticPills()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        refreshStaticPills()
        if (!hasMicPermission()) {
            statusText?.text = "Tap mic to grant microphone permission"
            return
        }
        if (!app.transcriptionEngine.isModelAvailableOnDisk()) {
            statusText?.text = "Model not downloaded · Tap mic to open NanoVoice"
            return
        }
        // Auto-start listening immediately when switching to NanoVoice keyboard!
        if (!recorder.isRecording.value && !isProcessing) {
            startRecording()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        mainHandler.removeCallbacks(backspaceRepeatRunnable)
        if (recorder.isRecording.value) {
            recorder.cancel()
        }
        waveformView?.setListening(false)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(backspaceRepeatRunnable)
        recorder.cancel()
        uiStateJob?.cancel()
        transcribeJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun bindObservers() {
        uiStateJob?.cancel()
        uiStateJob = scope.launch {
            launch {
                recorder.amplitude.collectLatest { amp ->
                    if (recorder.isRecording.value) {
                        waveformView?.pushAmplitude(amp)
                    }
                }
            }
            launch {
                recorder.elapsedMs.collectLatest { ms ->
                    if (recorder.isRecording.value && !isProcessing) {
                        val secs = ms / 1000L
                        statusText?.text = "Listening · %d:%02d  (tap to finish)".format(secs / 60, secs % 60)
                    }
                }
            }
            launch {
                app.settingsRepository.settings.collectLatest { s ->
                    updateModePill(s.transcriptMode)
                    updateLangPill(s.language)
                }
            }
            launch {
                app.transcriptionEngine.state.collectLatest { engineState ->
                    if (isProcessing) {
                        statusText?.text = when (engineState) {
                            EngineState.LOADING -> "Loading Cohere Nano model…"
                            EngineState.TRANSCRIBING -> "Transcribing…"
                            else -> "Finishing…"
                        }
                    }
                }
            }
        }
    }

    private fun refreshStaticPills() {
        val s = app.settingsRepository.settings.value
        updateModePill(s.transcriptMode)
        updateLangPill(s.language)
    }

    private fun updateModePill(mode: TranscriptMode) {
        modePill?.text = mode.label
    }

    private fun updateLangPill(lang: LanguageOption) {
        langPill?.text = lang.shortLabel
    }

    private fun onMicPressed() {
        if (isProcessing) return

        if (!hasMicPermission() || !app.transcriptionEngine.isModelAvailableOnDisk()) {
            openMainApp()
            return
        }

        if (recorder.isRecording.value) {
            stopAndTranscribe()
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        if (!recorder.start()) {
            statusText?.text = "Microphone busy or unavailable"
            return
        }
        waveformView?.setListening(true)
        cancelBtn?.visibility = View.VISIBLE
        micButton?.background = circleDrawable(COLOR_RECORDING)
        micIcon?.setImageResource(R.drawable.ic_stop)
        micIcon?.visibility = View.VISIBLE
        processingSpinner?.visibility = View.GONE
        statusText?.text = "Listening · 0:00  (tap to finish)"
    }

    private fun cancelRecording() {
        if (recorder.isRecording.value) {
            recorder.cancel()
        }
        resetIdleUi("Cancelled · Tap mic to dictate")
    }

    private fun stopAndTranscribe() {
        val samples = recorder.stop()
        waveformView?.setListening(false)
        cancelBtn?.visibility = View.INVISIBLE
        isProcessing = true
        micButton?.background = circleDrawable(COLOR_SURFACE)
        micIcon?.visibility = View.GONE
        processingSpinner?.visibility = View.VISIBLE
        statusText?.text = "Transcribing…"

        transcribeJob?.cancel()
        transcribeJob = scope.launch {
            try {
                val result = app.transcriptionEngine.transcribe(samples)
                isProcessing = false
                if (result.text.isNotEmpty()) {
                    commitWithSmartSpacing(result.text)
                    resetIdleUi("Done · ${result.inferenceMs} ms (${"%.1f".format(result.rtfx)}x)")
                    if (app.settingsRepository.settings.value.autoSwitchBack) {
                        delay(120L)
                        switchBackToPreviousKeyboard(fallbackPicker = false)
                    }
                } else {
                    resetIdleUi("No speech detected · Tap mic")
                }
            } catch (e: Exception) {
                isProcessing = false
                resetIdleUi("Error: ${e.message ?: "Transcription failed"}")
            }
        }
    }

    private fun resetIdleUi(message: String) {
        waveformView?.setListening(false)
        cancelBtn?.visibility = View.INVISIBLE
        micButton?.background = circleDrawable(COLOR_ACCENT)
        micIcon?.setImageResource(R.drawable.ic_mic)
        micIcon?.visibility = View.VISIBLE
        processingSpinner?.visibility = View.GONE
        statusText?.text = message
    }

    private fun commitWithSmartSpacing(text: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(1, 0)
        val needsLeadingSpace = !before.isNullOrEmpty() &&
            !before[0].isWhitespace() &&
            before[0] !in charArrayOf('(', '[', '{', '"', '\'', '\n')
        val toCommit = if (needsLeadingSpace) " $text" else text
        ic.commitText(toCommit, 1)
    }

    private fun performBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    private fun performEnterAction() {
        val ic = currentInputConnection ?: return
        val imeOptions = currentInputEditorInfo?.imeOptions ?: 0
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun switchBackToPreviousKeyboard(fallbackPicker: Boolean) {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToPreviousInputMethod()
        } else {
            val token = window?.window?.attributes?.token
            if (token != null) {
                @Suppress("DEPRECATION")
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                @Suppress("DEPRECATION")
                imm.switchToLastInputMethod(token)
            } else {
                false
            }
        }
        if (!switched && fallbackPicker) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
    }

    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun createActionKey(iconRes: Int, description: String, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            contentDescription = description
            background = roundedRectDrawable(COLOR_SURFACE, dp(14).toFloat())
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener { onClick() }
        }

    private fun circleDrawable(fillColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }

    private fun pillDrawable(fillColor: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }

    private fun roundedRectDrawable(fillColor: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val COLOR_BG = 0xFF000000.toInt()
        private const val COLOR_SURFACE = 0xFF141414.toInt()
        private const val COLOR_BORDER = 0xFF262626.toInt()
        private const val COLOR_ACCENT = 0xFF3DDC97.toInt()
        private const val COLOR_ACCENT_STROKE = 0x663DDC97.toInt()
        private const val COLOR_RECORDING = 0xFFFF5C5C.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFF9E9E9E.toInt()
    }
}
