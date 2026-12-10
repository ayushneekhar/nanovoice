package com.nanovoice.app.ime.panels

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.nanovoice.app.R
import com.nanovoice.app.data.LanguageOption
import com.nanovoice.app.data.TranscriptMode
import com.nanovoice.app.ime.KeyboardTheme
import com.nanovoice.app.ime.WaveformView

/**
 * Compact inline NanoVoice live dictation panel that sits cleanly inside the keyboard footprint,
 * keeping the user's text field clearly visible while words stream in live via Cohere Transcribe 2 Nano.
 */
class VoiceDictationPanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToggleTranscriptMode()
        fun onToggleLiveStreaming()
        fun onOpenSettings()
        fun onStopOrStartMic()
        fun onCancelDictation()
        fun onBackToQwerty()
        fun onBackspaceTap()
        fun onEnterTap()
    }

    var listener: Listener? = null

    private val handler = Handler(Looper.getMainLooper())
    private val modePill: TextView
    private val streamPill: TextView
    private val langPill: TextView
    private val statusText: TextView
    private val waveformView: WaveformView
    private val micButton: FrameLayout
    private val micIcon: ImageView
    private val spinner: ProgressBar

    private val backspaceRepeat = object : Runnable {
        override fun run() {
            listener?.onBackspaceTap()
            handler.postDelayed(this, 65L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(KeyboardTheme.BG)
        setPadding(dp(14), dp(10), dp(14), dp(12))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        // Top row: Clean/Verbatim pill + Live/Batch pill + Language pill + spacer + Cancel (X)
        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        modePill = createPill(KeyboardTheme.ACCENT, KeyboardTheme.ACCENT_BORDER) {
            listener?.onToggleTranscriptMode()
        }
        topRow.addView(modePill)

        streamPill = createPill(KeyboardTheme.TEXT_PRIMARY, KeyboardTheme.DIVIDER) {
            listener?.onToggleLiveStreaming()
        }.apply {
            (layoutParams as LayoutParams).marginStart = dp(6)
        }
        topRow.addView(streamPill)

        langPill = createPill(KeyboardTheme.TEXT_SECONDARY, KeyboardTheme.DIVIDER) {
            listener?.onOpenSettings()
        }.apply {
            (layoutParams as LayoutParams).marginStart = dp(6)
        }
        topRow.addView(langPill)

        topRow.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })

        val cancelBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            contentDescription = "Cancel dictation"
            setColorFilter(KeyboardTheme.TEXT_SECONDARY)
            background = circleBg(KeyboardTheme.KEY_MOD_BG)
            layoutParams = LayoutParams(dp(32), dp(32))
            setOnClickListener { listener?.onCancelDictation() }
        }
        topRow.addView(cancelBtn)
        addView(topRow)

        // Status line
        statusText = TextView(context).apply {
            text = "Listening · Live streaming…"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(KeyboardTheme.TEXT_SECONDARY)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(4)
            }
        }
        addView(statusText)

        // Compact live waveform visualizer
        waveformView = WaveformView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(42)).apply {
                bottomMargin = dp(10)
            }
        }
        addView(waveformView)

        // Bottom control row: QWERTY | Big Mic/Stop | Backspace + Enter
        val bottomRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val qwertyBtn = TextView(context).apply {
            text = "ABC"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(KeyboardTheme.TEXT_PRIMARY)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(12).toFloat())
            layoutParams = LayoutParams(dp(56), dp(46))
            setOnClickListener { listener?.onBackToQwerty() }
        }
        bottomRow.addView(qwertyBtn)

        bottomRow.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })

        micButton = FrameLayout(context).apply {
            layoutParams = LayoutParams(dp(62), dp(62))
            background = circleBg(KeyboardTheme.RECORDING_RED)
            isClickable = true
            isFocusable = true
            setOnClickListener { listener?.onStopOrStartMic() }
        }
        micIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_stop)
            setColorFilter(0xFF000000.toInt())
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
        }
        spinner = ProgressBar(context).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(KeyboardTheme.ACCENT)
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
        }
        micButton.addView(micIcon)
        micButton.addView(spinner)
        bottomRow.addView(micButton)

        bottomRow.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })

        val bkspBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_backspace)
            contentDescription = "Backspace"
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(12).toFloat())
            layoutParams = LayoutParams(dp(46), dp(46))
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        listener?.onBackspaceTap()
                        handler.postDelayed(backspaceRepeat, 340L)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        handler.removeCallbacks(backspaceRepeat)
                        true
                    }
                    else -> false
                }
            }
        }
        bottomRow.addView(bkspBtn)

        val enterBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_return)
            contentDescription = "Enter"
            background = roundedBg(KeyboardTheme.KEY_MOD_BG, dp(12).toFloat())
            layoutParams = LayoutParams(dp(46), dp(46)).apply { marginStart = dp(8) }
            setOnClickListener { listener?.onEnterTap() }
        }
        bottomRow.addView(enterBtn)

        addView(bottomRow)
    }

    fun updatePills(mode: TranscriptMode, lang: LanguageOption, liveStreaming: Boolean) {
        modePill.text = mode.label
        langPill.text = lang.shortLabel
        streamPill.text = if (liveStreaming) "Live" else "On Stop"
        streamPill.setTextColor(if (liveStreaming) KeyboardTheme.ACCENT else KeyboardTheme.TEXT_SECONDARY)
    }

    fun setStatus(message: String) {
        statusText.text = message
    }

    fun setRecordingVisual(isRecording: Boolean, isFinalizing: Boolean) {
        waveformView.setVisualizerState(isListening = isRecording, isFinalizing = isFinalizing)
        when {
            isFinalizing -> {
                micButton.background = circleBg(KeyboardTheme.KEY_MOD_BG)
                micIcon.visibility = View.GONE
                spinner.visibility = View.VISIBLE
            }
            isRecording -> {
                micButton.background = circleBg(KeyboardTheme.RECORDING_RED)
                micIcon.setImageResource(R.drawable.ic_stop)
                micIcon.setColorFilter(0xFF000000.toInt())
                micIcon.visibility = View.VISIBLE
                spinner.visibility = View.GONE
            }
            else -> {
                micButton.background = circleBg(KeyboardTheme.ACCENT)
                micIcon.setImageResource(R.drawable.ic_mic)
                micIcon.setColorFilter(0xFF000000.toInt())
                micIcon.visibility = View.VISIBLE
                spinner.visibility = View.GONE
            }
        }
    }

    fun pushAmplitude(amp: Float) {
        waveformView.pushAmplitude(amp)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(backspaceRepeat)
        super.onDetachedFromWindow()
    }

    private fun createPill(textColor: Int, strokeColor: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(textColor)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(KeyboardTheme.KEY_MOD_BG)
                setStroke(dp(1), strokeColor)
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnClickListener { onClick() }
        }

    private fun circleBg(fill: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
        }

    private fun roundedBg(fill: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
        }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
