package com.nanovoice.app.ime

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import com.nanovoice.app.data.AppSettings
import com.nanovoice.app.keyboard.swipe.QwertyGeometry
import com.nanovoice.app.keyboard.swipe.SwipeActivationPolicy
import com.nanovoice.app.keyboard.swipe.SwipePoint
import com.nanovoice.app.keyboard.swipe.SwipeSpacebarFlowSplitter
import com.nanovoice.app.training.SwipePointLog
import com.nanovoice.app.training.TapKeyMetrics
import com.nanovoice.app.keyboard.touch.AdaptiveTouchCalibrator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Custom Canvas-rendered Microsoft SwiftKey keyboard view with:
 * - Adjustable vertical height (70%–120%) & horizontal width with proportional typography
 * - Exact SwiftKey dark OLED/charcoal palette, indented home row, unbranded spacebar
 * - Multi-touch fast rollover tap typing
 * - Long-press `.` and `,` exact 4-key SwiftKey popup (`!  ,  .  ?`) with slide-to-select
 * - Long-press letter keys for secondary symbols (`@ # $ % & - + ( ) /` etc.)
 * - Hold & slide Spacebar for smooth cursor repositioning with crisp LRA tick haptics
 * - Hold-to-repeat Backspace + slide-left-from-Backspace to delete whole words
 * - Swipe-to-Type calibrated from exact runtime `a..z` key centers + silky continuous tapered
 *   quadratic Bezier ribbon trail (zero dots / zero overlapping round-cap beads!)
 */
class SwiftKeyKeyboardView(context: Context) : View(context) {

    interface Listener {
        fun onTextKey(text: String, tapMetrics: TapKeyMetrics? = null)
        fun onBackspaceTap()
        fun onBackspaceWordDelete()
        fun onSpaceTap()
        fun onEnterTap()
        fun onShiftTap()
        fun onShiftDoubleTap()
        fun onEmojiToggle()
        fun onCursorStep(delta: Int)
        fun onCursorVerticalStep(delta: Int)
        fun onSwipeCompleted(normalizedPath: List<SwipePoint>, timedPath: List<SwipePointLog> = emptyList())
        fun onSwipeWordBoundary(normalizedPath: List<SwipePoint>, timedPath: List<SwipePointLog> = emptyList())
    }

    private data class KeyBox(
        val spec: KeySpec,
        val rect: RectF,
        val rowIndex: Int
    )

    private data class TrailSample(
        val x: Float,
        val y: Float,
        val timeMs: Long
    )

    var listener: Listener? = null

    /** Per-key touch offsets; when enabled, letter taps resolve against shifted key cells. */
    var touchCalibrator: AdaptiveTouchCalibrator? = null
    var overlayView: KeyboardOverlayView? = null
    var haptics: HapticFeedbackHelper? = null

    // Configurable settings
    var showNumberRow: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                rebuildLayout()
            }
        }
    var heightPercent: Int = AppSettings.DEFAULT_KEYBOARD_HEIGHT_PERCENT
        set(value) {
            val clamped = value.coerceIn(
                AppSettings.MIN_KEYBOARD_HEIGHT_PERCENT,
                AppSettings.MAX_KEYBOARD_HEIGHT_PERCENT
            )
            if (field != clamped) {
                field = clamped
                rebuildLayout()
            }
        }
    var swipeEnabled: Boolean = true
    var showKeyPreview: Boolean = true
    var longPressDelayMs: Long = 280L

    var page: KeyboardPage = KeyboardPage.QWERTY
        set(value) {
            if (field != value) {
                field = value
                rebuildLayout()
            }
        }
    var shiftState: ShiftState = ShiftState.OFF
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var enterAction: EnterAction = EnterAction.NEWLINE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var rows: List<List<KeySpec>> = emptyList()
    private val keyBoxes = ArrayList<KeyBox>(52)
    private var currentInputType: Int = 0

    // Calibrated directly from runtime laid-out a..z key centers on every layout pass!
    private var layoutMapper: QwertyGeometry.LayoutMapper? = null

    // QWERTY letter cells for adaptive hit testing (rebuilt on every layout pass)
    private var letterCellBoxes: Array<KeyBox> = emptyArray()
    private var letterCellChars = CharArray(0)
    private var letterCellCx = FloatArray(0)
    private var letterCellCy = FloatArray(0)
    private var letterKeyW = 0f
    private var letterKeyH = 0f
    private var letterHalfSlotW = 0f
    private var letterHalfPitchH = 0f

    private val handler = Handler(Looper.getMainLooper())

    // Active pointer state
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var pressedKey: KeyBox? = null
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var downTimeMs = 0L
    private var pressedKeyRolledOver = false
    private var lastShiftTapMs = 0L

    // Gesture modes
    private enum class GestureMode {
        NONE,
        KEY_TAP,
        LONG_PRESS_SECONDARY,
        PUNCT_POPUP,
        SPACE_CURSOR,
        BACKSPACE_REPEAT,
        BACKSPACE_SLIDE_WORD,
        SWIPE_GLIDE
    }

    private var gestureMode = GestureMode.NONE

    // Punctuation 4-key popup state
    private var punctItems: List<String> = emptyList()
    private var punctPopupRect = RectF()
    private var punctSelectedIdx = 2
    private var punctDefaultIdx = 2
    private var punctAnchorDownX = 0f

    // Spacebar 2D trackpad cursor scrubbing state + iOS-style blank-keys fade
    private val spacebarTrackpad = SpacebarTrackpadController()
    private var keyContentAlpha: Float = 1f
    private var keyContentAlphaTarget: Float = 1f
    private var keyContentAlphaAnimator: ValueAnimator? = null

    // Backspace hold-to-delete-words & slide-delete state
    private var backspaceSlideAnchorX = 0f
    private var backspaceHoldWordCount = 0

    // Swipe-to-type continuous ribbon trail + SwiftKey Flow spacebar multi-word splitter
    private val trailSamples = ArrayList<TrailSample>(160)
    private val preSwipeSamples = ArrayList<TrailSample>(32)
    private val swipeTimedPath = ArrayList<SwipePointLog>(160)
    private var swipeWordStartTimeMs = 0L
    private val swipeFlowSplitter = SwipeSpacebarFlowSplitter()
    private var spacebarBounds: SwipeSpacebarFlowSplitter.SpacebarBounds? = null
    private var swipeStartChar: Char? = null
    private var swipeStartKeyWidthPx = 0f
    private var swipeTotalPathPx = 0f
    private var lastSwipeSampleX = 0f
    private var lastSwipeSampleY = 0f
    private var hasLastSwipeSample = false

    // Preallocated scratch structures for zero-GC continuous ribbon rendering
    private val ribbonPath = Path()
    private val glowPath = Path()
    private val spineX = FloatArray(MAX_SPINE_PTS)
    private val spineY = FloatArray(MAX_SPINE_PTS)
    private val spineLife = FloatArray(MAX_SPINE_PTS)
    private val leftEdgeX = FloatArray(MAX_SPINE_PTS)
    private val leftEdgeY = FloatArray(MAX_SPINE_PTS)
    private val rightEdgeX = FloatArray(MAX_SPINE_PTS)
    private val rightEdgeY = FloatArray(MAX_SPINE_PTS)

    // Paints (zero allocations in onDraw)
    private val bgPaint = Paint().apply { color = KeyboardTheme.BG }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_HINT
        textAlign = Paint.Align.CENTER
        textSize = sp(9.5f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_PRIMARY
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(1.85f)
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_PRIMARY
        style = Paint.Style.FILL
    }
    private val trailGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.ACCENT
        style = Paint.Style.FILL
    }
    private val trailCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7BFFCA.toInt() // Bright luminous mint core
        style = Paint.Style.FILL
    }
    private val iconPath = Path()

    private val longPressRunnable = Runnable {
        val key = pressedKey ?: return@Runnable
        if (gestureMode != GestureMode.KEY_TAP) return@Runnable

        when {
            key.spec.popupChoices != null -> {
                activatePunctPopup(key)
            }
            key.spec.code == KeyCode.SPACE -> {
                enterSpaceCursorMode(lastTouchX, lastTouchY)
                haptics?.tick(this)
            }
            key.spec.secondaryLabel != null -> {
                gestureMode = GestureMode.LONG_PRESS_SECONDARY
                haptics?.longPress(this)
                updateKeyPreview(key, key.spec.secondaryLabel, accent = true)
                invalidate()
            }
        }
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (gestureMode != GestureMode.BACKSPACE_REPEAT) return
            // SwiftKey-style hold-to-delete-words: after the ~500ms pause, smoothly accelerate
            // from 200ms down to 68ms per word with lighter crisp ticks at high speed
            backspaceHoldWordCount++
            listener?.onBackspaceWordDelete()
            val hapticIntensity = BackspaceWordDeleter.wordRepeatHapticIntensity(backspaceHoldWordCount)
            haptics?.tick(this@SwiftKeyKeyboardView, hapticIntensity)
            val nextDelayMs = BackspaceWordDeleter.wordRepeatIntervalMs(backspaceHoldWordCount)
            handler.postDelayed(this, nextDelayMs)
        }
    }

    init {
        rebuildLayout()
    }

    fun resetPageToQwerty() {
        currentInputType = 0
        page = KeyboardPage.QWERTY
    }

    fun setPageForEditorInfo(info: EditorInfo?, preserveManualOverride: Boolean = false) {
        val nextInputType = info?.inputType ?: 0
        val inputTypeChanged = currentInputType != nextInputType
        currentInputType = nextInputType
        val target = KeyboardLayoutModel.defaultPageForEditorInfo(info)
        if (!preserveManualOverride) {
            if (page != target) {
                page = target
            } else if (inputTypeChanged && target == KeyboardPage.NUMPAD) {
                rebuildLayout()
            }
        } else if (inputTypeChanged && page == KeyboardPage.NUMPAD && target == KeyboardPage.NUMPAD) {
            rebuildLayout()
        }
    }

    fun cancelActiveGestures() {
        cancelTimers()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedKey = null
        gestureMode = GestureMode.NONE
        spacebarTrackpad.reset()
        parent?.requestDisallowInterceptTouchEvent(false)
        backspaceHoldWordCount = 0
        swipeStartChar = null
        swipeStartKeyWidthPx = 0f
        swipeTotalPathPx = 0f
        hasLastSwipeSample = false
        preSwipeSamples.clear()
        swipeTimedPath.clear()
        swipeWordStartTimeMs = 0L
        overlayView?.clearAll()
        trailSamples.clear()
        swipeFlowSplitter.reset()
        if (keyContentAlphaTarget < 1f || keyContentAlpha < 1f) {
            animateKeyContentAlpha(1f)
        }
        invalidate()
    }

    private fun rebuildLayout() {
        rows = KeyboardLayoutModel.buildRows(page, showNumberRow, currentInputType)
        if (width > 0 && height > 0) {
            layoutKeys(width, height)
        }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val rowCount = rows.size.coerceAtLeast(4)
        val heightScale = heightPercent / 100f
        val baseRowH = when {
            page.isNumpad -> dp(56f)
            rowCount >= 5 -> dp(49.5f)
            else -> dp(54f)
        }
        val scaledRowH = baseRowH * heightScale
        val totalH = (rowCount * scaledRowH + dp(10f) * heightScale).toInt().coerceAtLeast(dp(160f).toInt())
        setMeasuredDimension(w, totalH)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys(w, h)
    }

    private fun layoutKeys(w: Int, h: Int) {
        keyBoxes.clear()
        if (w <= 0 || h <= 0 || rows.isEmpty()) return

        val heightScale = (heightPercent / 100f).coerceIn(0.70f, 1.20f)
        val padH = if (page.isNumpad) dp(5.5f) else dp(3.5f)
        val padTop = dp(4.5f) * heightScale
        val padBottom = dp(6.0f) * heightScale
        val hGap = if (page.isNumpad) dp(6.0f) else dp(4.2f)
        val vGap = dp(7.2f) * heightScale

        val usableW = w - padH * 2f
        val usableH = h - padTop - padBottom
        val rowCount = rows.size
        val rowH = (usableH - vGap * (rowCount - 1)) / rowCount

        val letterCenters = if (page == KeyboardPage.QWERTY) HashMap<Char, SwipePoint>(26) else null
        spacebarBounds = null

        for (rIdx in rows.indices) {
            val row = rows[rIdx]
            val top = padTop + rIdx * (rowH + vGap)
            val bottom = top + rowH

            // 9-key home row indented 0.5 key on left & right just like SwiftKey
            val isIndented9KeyRow = row.size == 9 && row.all { !it.isModifier }
            val totalWeight = if (isIndented9KeyRow) 10f else row.sumOf { it.weight.toDouble() }.toFloat()
            val rowStartOffset = if (isIndented9KeyRow) usableW * (0.5f / 10f) else 0f

            var x = padH + rowStartOffset
            for (kIdx in row.indices) {
                val spec = row[kIdx]
                val slotW = usableW * (spec.weight / totalWeight)
                val left = x + hGap / 2f
                val right = x + slotW - hGap / 2f
                val rect = RectF(left, top, right, bottom)
                keyBoxes.add(KeyBox(spec, rect, rIdx))

                if (spec.code == KeyCode.SPACE) {
                    spacebarBounds = SwipeSpacebarFlowSplitter.SpacebarBounds(
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom
                    )
                }
                if (letterCenters != null && isSwipeableLetterKey(spec)) {
                    letterCenters[spec.primaryLabel[0]] = SwipePoint(rect.centerX(), rect.centerY())
                }
                x += slotW
            }
        }

        if (letterCenters != null && letterCenters.size == 26) {
            layoutMapper = QwertyGeometry.LayoutMapper.fromKeyCenters(letterCenters)
        }
        rebuildLetterCells(hGap, vGap)
    }

    private fun rebuildLetterCells(hGap: Float, vGap: Float) {
        val letters = if (page == KeyboardPage.QWERTY) keyBoxes.filter { isSwipeableLetterKey(it.spec) } else emptyList()
        if (letters.size != 26) {
            letterCellBoxes = emptyArray()
            letterCellChars = CharArray(0)
            return
        }
        letterCellBoxes = letters.toTypedArray()
        letterCellChars = CharArray(26) { letters[it].spec.primaryLabel[0] }
        letterCellCx = FloatArray(26) { letters[it].rect.centerX() }
        letterCellCy = FloatArray(26) { letters[it].rect.centerY() }
        val sample = letters[0].rect
        letterKeyW = sample.width()
        letterKeyH = sample.height()
        letterHalfSlotW = (sample.width() + hGap) / 2f
        letterHalfPitchH = (sample.height() + vGap) / 2f
        if (letterKeyW > 0f && letterKeyH > 0f) {
            touchCalibrator?.updateLayoutRatios(
                slotOverKeyWidth = (2f * letterHalfSlotW) / letterKeyW,
                pitchOverKeyHeight = (2f * letterHalfPitchH) / letterKeyH
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val radius = if (page.isNumpad) dp(8.5f) else dp(6.5f)
        val contentAlphaInt = (keyContentAlpha * 255f).toInt().coerceIn(0, 255)
        for (box in keyBoxes) {
            val isPressed = (
                box === pressedKey &&
                    gestureMode != GestureMode.SWIPE_GLIDE &&
                    gestureMode != GestureMode.SPACE_CURSOR
                )
            val spec = box.spec
            val rect = box.rect

            keyPaint.color = when {
                spec.code == KeyCode.SPACE && !page.isNumpad -> {
                    if (isPressed) KeyboardTheme.SPACE_BG_PRESSED else KeyboardTheme.SPACE_BG
                }
                spec.isModifier -> {
                    if (isPressed) KeyboardTheme.KEY_MOD_BG_PRESSED else KeyboardTheme.KEY_MOD_BG
                }
                else -> {
                    if (isPressed) KeyboardTheme.KEY_BG_PRESSED else KeyboardTheme.KEY_BG
                }
            }
            canvas.drawRoundRect(rect, radius, radius, keyPaint)

            if (contentAlphaInt > 0) {
                when (spec.code) {
                    KeyCode.SHIFT -> drawShiftIcon(canvas, rect, contentAlphaInt)
                    KeyCode.BACKSPACE -> drawBackspaceIcon(canvas, rect, contentAlphaInt)
                    KeyCode.EMOJI -> drawEmojiIcon(canvas, rect, contentAlphaInt)
                    KeyCode.ENTER -> drawEnterIcon(canvas, rect, contentAlphaInt)
                    KeyCode.SPACE -> drawSpaceLabel(canvas, rect, contentAlphaInt)
                    else -> drawTextKey(canvas, box, contentAlphaInt)
                }
            }
        }

        // Draw silky continuous tapered quadratic Bezier swipe ribbon
        drawSwipeRibbon(canvas)
    }

    private fun drawTextKey(canvas: Canvas, box: KeyBox, contentAlpha: Int) {
        val spec = box.spec
        val rect = box.rect
        val label = displayLabelFor(spec)

        // Scale typography smoothly when keyboard is resized smaller/larger
        val fontScale = (heightPercent / 100f).coerceIn(0.82f, 1.12f)
        val isSmallText = label.length >= 2 || (spec.isModifier && spec.code != KeyCode.COMMA && spec.code != KeyCode.PERIOD && !page.isNumpad)
        val isNumpadDigit = page.isNumpad && label.length == 1 && label[0].isDigit()
        keyTextPaint.textSize = when {
            isNumpadDigit -> sp(25.5f * fontScale)
            page.isNumpad && label.length == 1 -> sp(22f * fontScale)
            isSmallText -> sp(14.5f * fontScale)
            spec.code == KeyCode.COMMA || spec.code == KeyCode.PERIOD -> sp(22.5f * fontScale)
            else -> sp(22f * fontScale)
        }
        keyTextPaint.color = KeyboardTheme.TEXT_PRIMARY
        keyTextPaint.alpha = contentAlpha

        val fm = keyTextPaint.fontMetrics
        val hintTop = spec.hintTopLabel
        if (page == KeyboardPage.PHONE_PAD && hintTop != null) {
            // Classic dialer style: large digit centered slightly above crisp ABC/DEF sub-label
            val cy = rect.centerY() - dp(4.5f) * fontScale - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, rect.centerX(), cy, keyTextPaint)
            hintTextPaint.textAlign = Paint.Align.CENTER
            hintTextPaint.textSize = sp(9.0f * fontScale)
            hintTextPaint.color = KeyboardTheme.TEXT_SECONDARY
            hintTextPaint.alpha = contentAlpha
            canvas.drawText(hintTop, rect.centerX(), rect.bottom - dp(7.0f) * fontScale, hintTextPaint)
            return
        }

        val yOffset = if (hintTop != null) dp(3.5f) * fontScale else 0f
        val cy = rect.centerY() + yOffset - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, rect.centerX(), cy, keyTextPaint)

        if (hintTop != null) {
            hintTextPaint.textAlign = Paint.Align.CENTER
            hintTextPaint.textSize = sp(9.5f * fontScale)
            hintTextPaint.color = KeyboardTheme.TEXT_SECONDARY
            hintTextPaint.alpha = contentAlpha
            canvas.drawText(hintTop, rect.centerX(), rect.top + dp(12f) * fontScale, hintTextPaint)
        } else if (spec.secondaryLabel != null && (page == KeyboardPage.QWERTY || page.isNumpad)) {
            hintTextPaint.textAlign = Paint.Align.RIGHT
            hintTextPaint.textSize = sp(if (page.isNumpad) 9.5f * fontScale else 8.5f * fontScale)
            hintTextPaint.color = KeyboardTheme.TEXT_HINT
            hintTextPaint.alpha = contentAlpha
            val rightInset = if (page.isNumpad) dp(6.0f) else dp(3.2f)
            val topInset = if (page.isNumpad) dp(12.5f) else dp(10f)
            canvas.drawText(spec.secondaryLabel, rect.right - rightInset, rect.top + topInset * fontScale, hintTextPaint)
        }
    }

    private fun drawSpaceLabel(canvas: Canvas, rect: RectF, contentAlpha: Int) {
        if (page.isNumpad) {
            val cx = rect.centerX()
            val cy = rect.centerY() + dp(1.5f)
            val halfW = dp(8.5f)
            val h = dp(3.6f)
            iconStrokePaint.color = KeyboardTheme.TEXT_SECONDARY
            iconStrokePaint.alpha = contentAlpha
            iconPath.reset()
            iconPath.moveTo(cx - halfW, cy - h)
            iconPath.lineTo(cx - halfW, cy + h)
            iconPath.lineTo(cx + halfW, cy + h)
            iconPath.lineTo(cx + halfW, cy - h)
            canvas.drawPath(iconPath, iconStrokePaint)
        }
    }

    private fun drawShiftIcon(canvas: Canvas, rect: RectF, contentAlpha: Int) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val s = dp(9.0f) * (heightPercent / 100f).coerceIn(0.82f, 1.12f)

        iconPath.reset()
        iconPath.moveTo(cx, cy - s * 1.05f)
        iconPath.lineTo(cx + s * 1.05f, cy + s * 0.05f)
        iconPath.lineTo(cx + s * 0.45f, cy + s * 0.05f)
        iconPath.lineTo(cx + s * 0.45f, cy + s * 0.85f)
        iconPath.lineTo(cx - s * 0.45f, cy + s * 0.85f)
        iconPath.lineTo(cx - s * 0.45f, cy + s * 0.05f)
        iconPath.lineTo(cx - s * 1.05f, cy + s * 0.05f)
        iconPath.close()

        when (shiftState) {
            ShiftState.OFF -> {
                iconStrokePaint.color = KeyboardTheme.TEXT_PRIMARY
                iconStrokePaint.alpha = contentAlpha
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            ShiftState.SHIFTED -> {
                iconFillPaint.color = KeyboardTheme.TEXT_PRIMARY
                iconFillPaint.alpha = contentAlpha
                canvas.drawPath(iconPath, iconFillPaint)
            }
            ShiftState.CAPS_LOCK -> {
                iconFillPaint.color = KeyboardTheme.ACCENT
                iconFillPaint.alpha = contentAlpha
                canvas.drawPath(iconPath, iconFillPaint)
                canvas.drawRoundRect(
                    cx - s * 0.55f,
                    cy + s * 1.10f,
                    cx + s * 0.55f,
                    cy + s * 1.32f,
                    dp(1f),
                    dp(1f),
                    iconFillPaint
                )
            }
        }
    }

    private fun drawBackspaceIcon(canvas: Canvas, rect: RectF, contentAlpha: Int) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val sc = (heightPercent / 100f).coerceIn(0.82f, 1.12f)
        val w = dp(11.0f) * sc
        val h = dp(7.4f) * sc

        iconStrokePaint.color = if (gestureMode == GestureMode.BACKSPACE_SLIDE_WORD) {
            KeyboardTheme.RECORDING_RED
        } else {
            KeyboardTheme.TEXT_PRIMARY
        }
        iconStrokePaint.alpha = contentAlpha

        iconPath.reset()
        iconPath.moveTo(cx - w, cy)
        iconPath.lineTo(cx - w * 0.42f, cy - h)
        iconPath.lineTo(cx + w * 0.92f, cy - h)
        iconPath.lineTo(cx + w * 0.92f, cy + h)
        iconPath.lineTo(cx - w * 0.42f, cy + h)
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)

        val xr = dp(3.1f) * sc
        val xCx = cx + dp(2.0f) * sc
        canvas.drawLine(xCx - xr, cy - xr, xCx + xr, cy + xr, iconStrokePaint)
        canvas.drawLine(xCx + xr, cy - xr, xCx - xr, cy + xr, iconStrokePaint)
    }

    private fun drawEmojiIcon(canvas: Canvas, rect: RectF, contentAlpha: Int) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = dp(9.0f) * (heightPercent / 100f).coerceIn(0.82f, 1.12f)
        iconStrokePaint.color = KeyboardTheme.TEXT_PRIMARY
        iconStrokePaint.alpha = contentAlpha
        iconFillPaint.color = KeyboardTheme.TEXT_PRIMARY
        iconFillPaint.alpha = contentAlpha

        canvas.drawCircle(cx, cy, r, iconStrokePaint)
        canvas.drawCircle(cx - r * 0.34f, cy - r * 0.22f, dp(1.3f), iconFillPaint)
        canvas.drawCircle(cx + r * 0.34f, cy - r * 0.22f, dp(1.3f), iconFillPaint)

        val arcRect = RectF(cx - r * 0.52f, cy - r * 0.40f, cx + r * 0.52f, cy + r * 0.55f)
        canvas.drawArc(arcRect, 20f, 140f, false, iconStrokePaint)
    }

    private fun drawEnterIcon(canvas: Canvas, rect: RectF, contentAlpha: Int) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val sc = (heightPercent / 100f).coerceIn(0.82f, 1.12f)
        iconStrokePaint.color = KeyboardTheme.TEXT_PRIMARY
        iconStrokePaint.alpha = contentAlpha
        iconFillPaint.color = KeyboardTheme.TEXT_PRIMARY
        iconFillPaint.alpha = contentAlpha

        when (enterAction) {
            EnterAction.SEARCH -> {
                val r = dp(6.4f) * sc
                val ox = cx - dp(2f)
                val oy = cy - dp(2f)
                canvas.drawCircle(ox, oy, r, iconStrokePaint)
                canvas.drawLine(ox + r * 0.72f, oy + r * 0.72f, ox + r * 1.48f, oy + r * 1.48f, iconStrokePaint)
            }
            EnterAction.SEND -> {
                val s = dp(9.0f) * sc
                iconPath.reset()
                iconPath.moveTo(cx - s, cy - s * 0.8f)
                iconPath.lineTo(cx + s, cy)
                iconPath.lineTo(cx - s, cy + s * 0.8f)
                iconPath.lineTo(cx - s * 0.55f, cy)
                iconPath.close()
                iconFillPaint.color = KeyboardTheme.ACCENT
                iconFillPaint.alpha = contentAlpha
                canvas.drawPath(iconPath, iconFillPaint)
            }
            EnterAction.DONE -> {
                val s = dp(8.5f) * sc
                iconPath.reset()
                iconPath.moveTo(cx - s * 0.85f, cy + dp(1f))
                iconPath.lineTo(cx - s * 0.15f, cy + s * 0.75f)
                iconPath.lineTo(cx + s * 0.95f, cy - s * 0.65f)
                iconStrokePaint.color = KeyboardTheme.ACCENT
                iconStrokePaint.alpha = contentAlpha
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterAction.GO, EnterAction.NEXT -> {
                val s = dp(8.2f) * sc
                canvas.drawLine(cx - s, cy, cx + s, cy, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx + s * 0.35f, cy - s * 0.65f)
                iconPath.lineTo(cx + s, cy)
                iconPath.lineTo(cx + s * 0.35f, cy + s * 0.65f)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterAction.NEWLINE -> {
                val w = dp(9.0f) * sc
                val h = dp(5.0f) * sc
                iconPath.reset()
                iconPath.moveTo(cx + w * 0.85f, cy - h)
                iconPath.lineTo(cx + w * 0.85f, cy + h * 0.4f)
                iconPath.lineTo(cx - w * 0.75f, cy + h * 0.4f)
                canvas.drawPath(iconPath, iconStrokePaint)

                iconPath.reset()
                iconPath.moveTo(cx - w * 0.25f, cy + h * 0.4f - dp(4.2f))
                iconPath.lineTo(cx - w * 0.85f, cy + h * 0.4f)
                iconPath.lineTo(cx - w * 0.25f, cy + h * 0.4f + dp(4.2f))
                canvas.drawPath(iconPath, iconStrokePaint)
            }
        }
    }

    /**
     * Renders a silky-smooth continuous tapered Bezier ribbon (zero dots, zero round-cap beads!).
     * Uses midpoint quadratic Bezier subdivision + single filled ribbon polygon with outer mint glow
     * and crisp luminous core.
     */
    private fun drawSwipeRibbon(canvas: Canvas) {
        if (trailSamples.size < 2) return
        val now = SystemClock.uptimeMillis()
        while (trailSamples.isNotEmpty() && now - trailSamples[0].timeMs > TRAIL_FADE_MS) {
            trailSamples.removeAt(0)
        }
        val rawCount = trailSamples.size
        if (rawCount < 2) return

        // Subdivide raw samples via quadratic Bezier midpoint curve into a smooth spine
        var spineCount = 0
        fun pushSpine(x: Float, y: Float, life: Float) {
            if (spineCount >= MAX_SPINE_PTS) return
            if (spineCount > 0) {
                val dx = x - spineX[spineCount - 1]
                val dy = y - spineY[spineCount - 1]
                if (dx * dx + dy * dy < 1.5f) return
            }
            spineX[spineCount] = x
            spineY[spineCount] = y
            spineLife[spineCount] = life
            spineCount++
        }

        val first = trailSamples[0]
        val firstLife = (1f - (now - first.timeMs).coerceIn(0L, TRAIL_FADE_MS) / TRAIL_FADE_MS.toFloat())
        pushSpine(first.x, first.y, firstLife)

        if (rawCount == 2) {
            val second = trailSamples[1]
            val secondLife = (1f - (now - second.timeMs).coerceIn(0L, TRAIL_FADE_MS) / TRAIL_FADE_MS.toFloat())
            pushSpine(second.x, second.y, secondLife)
        } else {
            var prevMidX = first.x
            var prevMidY = first.y
            var prevMidLife = firstLife

            for (i in 1 until rawCount - 1) {
                val ctrl = trailSamples[i]
                val next = trailSamples[i + 1]
                val midX = (ctrl.x + next.x) * 0.5f
                val midY = (ctrl.y + next.y) * 0.5f
                val nextLife = (1f - (now - next.timeMs).coerceIn(0L, TRAIL_FADE_MS) / TRAIL_FADE_MS.toFloat())
                val ctrlLife = (1f - (now - ctrl.timeMs).coerceIn(0L, TRAIL_FADE_MS) / TRAIL_FADE_MS.toFloat())
                val midLife = (ctrlLife + nextLife) * 0.5f

                // 3-step smooth quadratic Bezier subdivision per control point
                for (step in 1..3) {
                    val t = step / 3f
                    val u = 1f - t
                    val bx = u * u * prevMidX + 2f * u * t * ctrl.x + t * t * midX
                    val by = u * u * prevMidY + 2f * u * t * ctrl.y + t * t * midY
                    val bl = u * prevMidLife + t * midLife
                    pushSpine(bx, by, bl)
                }
                prevMidX = midX
                prevMidY = midY
                prevMidLife = midLife
            }

            val last = trailSamples[rawCount - 1]
            val lastLife = (1f - (now - last.timeMs).coerceIn(0L, TRAIL_FADE_MS) / TRAIL_FADE_MS.toFloat())
            pushSpine(last.x, last.y, lastLife)
        }

        if (spineCount < 2) return

        val tipLife = spineLife[spineCount - 1].coerceIn(0f, 1f)
        if (tipLife <= 0.01f) return

        // Outer mint glow ribbon (bold, soft halo)
        buildTaperedRibbonPath(glowPath, spineCount, maxHalfWidth = dp(9.0f), minHalfWidth = dp(0.9f))
        trailGlowPaint.alpha = (105f * tipLife).toInt().coerceIn(0, 120)
        canvas.drawPath(glowPath, trailGlowPaint)

        // Crisp luminous continuous core ribbon (~1.7x thicker with sleek tapered tail)
        buildTaperedRibbonPath(ribbonPath, spineCount, maxHalfWidth = dp(5.4f), minHalfWidth = dp(0.75f))
        trailCorePaint.alpha = (240f * tipLife).toInt().coerceIn(0, 245)
        canvas.drawPath(ribbonPath, trailCorePaint)

        postInvalidateOnAnimation()
    }

    private fun buildTaperedRibbonPath(
        outPath: Path,
        n: Int,
        maxHalfWidth: Float,
        minHalfWidth: Float
    ) {
        outPath.reset()
        var lastNx = 0f
        var lastNy = -1f

        for (i in 0 until n) {
            val tx: Float
            val ty: Float
            when (i) {
                0 -> {
                    tx = spineX[1] - spineX[0]
                    ty = spineY[1] - spineY[0]
                }
                n - 1 -> {
                    tx = spineX[n - 1] - spineX[n - 2]
                    ty = spineY[n - 1] - spineY[n - 2]
                }
                else -> {
                    tx = spineX[i + 1] - spineX[i - 1]
                    ty = spineY[i + 1] - spineY[i - 1]
                }
            }
            val len = hypot(tx.toDouble(), ty.toDouble()).toFloat()
            val nx: Float
            val ny: Float
            if (len > 1e-4f) {
                nx = -ty / len
                ny = tx / len
                lastNx = nx
                lastNy = ny
            } else {
                nx = lastNx
                ny = lastNy
            }

            val posFrac = i.toFloat() / (n - 1).toFloat()
            val life = spineLife[i].coerceIn(0f, 1f)
            // Bold body with sleek ease-out taper toward pinpoint tail
            val taper = posFrac.pow(0.78f) * life
            val halfW = minHalfWidth + (maxHalfWidth - minHalfWidth) * taper

            leftEdgeX[i] = spineX[i] + nx * halfW
            leftEdgeY[i] = spineY[i] + ny * halfW
            rightEdgeX[i] = spineX[i] - nx * halfW
            rightEdgeY[i] = spineY[i] - ny * halfW
        }

        // Forward along left edge
        outPath.moveTo(leftEdgeX[0], leftEdgeY[0])
        for (i in 1 until n) {
            outPath.lineTo(leftEdgeX[i], leftEdgeY[i])
        }

        // Smooth rounded semicircular tip cap at the finger position
        val tipX = spineX[n - 1]
        val tipY = spineY[n - 1]
        val tipR = hypot((leftEdgeX[n - 1] - tipX).toDouble(), (leftEdgeY[n - 1] - tipY).toDouble()).toFloat()
        if (tipR > 0.5f) {
            val baseAngle = kotlin.math.atan2(
                (leftEdgeY[n - 1] - tipY).toDouble(),
                (leftEdgeX[n - 1] - tipX).toDouble()
            )
            // Sweep -180 degrees around the front of the tip to rightEdge[n-1]
            for (step in 1..6) {
                val a = baseAngle - Math.PI * (step / 6.0)
                outPath.lineTo(
                    tipX + (cos(a) * tipR).toFloat(),
                    tipY + (sin(a) * tipR).toFloat()
                )
            }
        }

        // Return along right edge to tail
        for (i in n - 1 downTo 0) {
            outPath.lineTo(rightEdgeX[i], rightEdgeY[i])
        }
        outPath.close()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex

        when (actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val id = event.getPointerId(0)
                startPointerDown(id, event.x, event.y, event.eventTime)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // Never let a stray secondary finger/palm graze abort an active swipe or scrub gesture
                if (gestureMode == GestureMode.SWIPE_GLIDE ||
                    gestureMode == GestureMode.SPACE_CURSOR ||
                    gestureMode == GestureMode.PUNCT_POPUP ||
                    gestureMode == GestureMode.BACKSPACE_SLIDE_WORD
                ) {
                    return true
                }
                if (gestureMode == GestureMode.KEY_TAP && pressedKey != null) {
                    commitKeyTap(pressedKey!!)
                    cancelTimers()
                    overlayView?.clearAll()
                }
                val id = event.getPointerId(actionIndex)
                startPointerDown(id, event.getX(actionIndex), event.getY(actionIndex), event.eventTime)
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    handlePointerMove(event, idx)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(actionIndex)
                if (id == activePointerId) {
                    finishPointerUp(event.getX(actionIndex), event.getY(actionIndex), event.eventTime)
                }
            }

            MotionEvent.ACTION_UP -> {
                val id = event.getPointerId(actionIndex)
                if (id == activePointerId) {
                    finishPointerUp(event.getX(actionIndex), event.getY(actionIndex), event.eventTime)
                } else {
                    cancelActiveGestures()
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelActiveGestures()
            }
        }
        return true
    }

    private fun startPointerDown(pointerId: Int, x: Float, y: Float, eventTimeMs: Long) {
        cancelTimers()
        if (keyContentAlphaTarget < 1f) {
            animateKeyContentAlpha(1f)
        }
        activePointerId = pointerId
        downX = x
        downY = y
        lastTouchX = x
        lastTouchY = y
        downTimeMs = eventTimeMs
        pressedKeyRolledOver = false
        swipeStartChar = null
        swipeStartKeyWidthPx = 0f
        swipeTotalPathPx = 0f
        hasLastSwipeSample = false
        preSwipeSamples.clear()
        swipeTimedPath.clear()
        swipeWordStartTimeMs = 0L

        val hit = findKeyAt(x, y)
        pressedKey = hit
        if (hit == null) {
            gestureMode = GestureMode.NONE
            invalidate()
            return
        }

        haptics?.tap(this)

        when (hit.spec.code) {
            KeyCode.BACKSPACE -> {
                gestureMode = GestureMode.BACKSPACE_REPEAT
                backspaceSlideAnchorX = x
                backspaceHoldWordCount = 0
                listener?.onBackspaceTap()
                handler.postDelayed(backspaceRepeatRunnable, BACKSPACE_HOLD_INITIAL_DELAY_MS)
            }
            KeyCode.SHIFT -> {
                gestureMode = GestureMode.KEY_TAP
                val now = SystemClock.uptimeMillis()
                if (now - lastShiftTapMs <= DOUBLE_TAP_MS) {
                    lastShiftTapMs = 0L
                    listener?.onShiftDoubleTap()
                } else {
                    lastShiftTapMs = now
                    listener?.onShiftTap()
                }
            }
            KeyCode.SWITCH_SYMBOLS_1 -> {
                gestureMode = GestureMode.NONE
                page = KeyboardPage.SYMBOLS_1
            }
            KeyCode.SWITCH_SYMBOLS_2 -> {
                gestureMode = GestureMode.NONE
                page = KeyboardPage.SYMBOLS_2
            }
            KeyCode.SWITCH_ABC -> {
                gestureMode = GestureMode.NONE
                page = KeyboardPage.QWERTY
            }
            KeyCode.EMOJI -> {
                gestureMode = GestureMode.NONE
                listener?.onEmojiToggle()
            }
            KeyCode.SPACE -> {
                gestureMode = GestureMode.KEY_TAP
                spacebarTrackpad.reset()
                if (!page.isNumpad) {
                    handler.postDelayed(longPressRunnable, longPressDelayMs)
                }
            }
            KeyCode.PERIOD, KeyCode.COMMA -> {
                gestureMode = GestureMode.KEY_TAP
                handler.postDelayed(longPressRunnable, longPressDelayMs)
            }
            else -> {
                gestureMode = GestureMode.KEY_TAP
                if (showKeyPreview && !page.isNumpad && hit.spec.code == KeyCode.CHAR) {
                    updateKeyPreview(hit, displayLabelFor(hit.spec), accent = false)
                }
                if (hit.spec.popupChoices != null || hit.spec.secondaryLabel != null) {
                    handler.postDelayed(longPressRunnable, longPressDelayMs)
                }
                if (swipeEnabled && page == KeyboardPage.QWERTY && isSwipeableLetterKey(hit.spec)) {
                    swipeStartChar = hit.spec.primaryLabel[0]
                    swipeStartKeyWidthPx = hit.rect.width()
                    swipeFlowSplitter.reset()
                    trailSamples.clear()
                    preSwipeSamples.add(TrailSample(x, y, eventTimeMs))
                }
            }
        }
        invalidate()
    }

    private fun handlePointerMove(event: MotionEvent, pointerIdx: Int) {
        val x = event.getX(pointerIdx)
        val y = event.getY(pointerIdx)
        lastTouchX = x
        lastTouchY = y
        val dx = x - downX
        val dy = y - downY

        when (gestureMode) {
            GestureMode.PUNCT_POPUP -> {
                updatePunctPopupSelection(x)
            }

            GestureMode.SPACE_CURSOR -> {
                stepSpacebarCursor(x, y)
            }

            GestureMode.BACKSPACE_REPEAT -> {
                if (x - backspaceSlideAnchorX < -dp(24f)) {
                    handler.removeCallbacks(backspaceRepeatRunnable)
                    backspaceHoldWordCount = 0
                    gestureMode = GestureMode.BACKSPACE_SLIDE_WORD
                    listener?.onBackspaceWordDelete()
                    haptics?.longPress(this)
                    backspaceSlideAnchorX = x
                    invalidate()
                }
            }

            GestureMode.BACKSPACE_SLIDE_WORD -> {
                val delta = x - backspaceSlideAnchorX
                if (delta <= -dp(30f)) {
                    listener?.onBackspaceWordDelete()
                    haptics?.tick(this)
                    backspaceSlideAnchorX = x
                }
            }

            GestureMode.SWIPE_GLIDE -> {
                val histCount = event.historySize
                for (h in 0 until histCount) {
                    appendSwipeSample(
                        event.getHistoricalX(pointerIdx, h),
                        event.getHistoricalY(pointerIdx, h),
                        event.getHistoricalEventTime(h),
                        force = false
                    )
                }
                appendSwipeSample(x, y, event.eventTime, force = false)
                invalidate()
            }

            GestureMode.KEY_TAP -> {
                val key = pressedKey ?: return
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

                // Instant zero-delay SwiftKey click-and-drag on `.` and `,` -> immediately opens `! , . ?` popup!
                if (!page.isNumpad && key.spec.popupChoices != null && abs(dx) >= dp(10f)) {
                    cancelTimers()
                    activatePunctPopup(key)
                    updatePunctPopupSelection(x)
                    return
                }

                // Spacebar immediate horizontal or vertical slide -> 2D trackpad cursor mode (QWERTY/Symbols only)
                if (!page.isNumpad && key.spec.code == KeyCode.SPACE) {
                    val activation = spacebarTrackpad.checkImmediateActivation(
                        dxPx = dx,
                        dyPx = dy,
                        density = resources.displayMetrics.density
                    )
                    if (activation != null) {
                        cancelTimers()
                        val initialAxis = when {
                            activation.horizontalSteps != 0 -> SpacebarTrackpadController.Axis.HORIZONTAL
                            activation.verticalSteps != 0 -> SpacebarTrackpadController.Axis.VERTICAL
                            else -> SpacebarTrackpadController.Axis.NONE
                        }
                        enterSpaceCursorMode(x, y, initialAxis = initialAxis)
                        dispatchCursorStepDelta(activation)
                        return
                    }
                }

                // Cancel long-press timer once thumb clearly moves away from touch-down
                if (dist >= dp(14f) && key.spec.popupChoices == null && key.spec.code != KeyCode.SPACE) {
                    handler.removeCallbacks(longPressRunnable)
                }

                // Enter Swipe-to-Type ONLY on a clearly deliberate glide across keys (never hair-trigger!)
                if (swipeEnabled && page == KeyboardPage.QWERTY && isSwipeableLetterKey(key.spec)) {
                    if (preSwipeSamples.size < MAX_PRE_SWIPE_SAMPLES) {
                        preSwipeSamples.add(TrailSample(x, y, event.eventTime))
                    }
                    val curHit = findKeyAt(x, y)
                    val isDifferentKey = curHit != null && curHit !== key
                    val elapsedMs = (event.eventTime - downTimeMs).coerceAtLeast(0L)
                    if (SwipeActivationPolicy.shouldActivateSwipe(
                            downX = downX,
                            downY = downY,
                            currentX = x,
                            currentY = y,
                            startKeyLeft = key.rect.left,
                            startKeyTop = key.rect.top,
                            startKeyRight = key.rect.right,
                            startKeyBottom = key.rect.bottom,
                            isDifferentKey = isDifferentKey,
                            elapsedMs = elapsedMs,
                            density = resources.displayMetrics.density
                        )
                    ) {
                        cancelTimers()
                        overlayView?.clearAll()
                        gestureMode = GestureMode.SWIPE_GLIDE
                        pressedKey = null
                        swipeFlowSplitter.reset()
                        trailSamples.clear()
                        swipeTimedPath.clear()
                        swipeWordStartTimeMs = preSwipeSamples.firstOrNull()?.timeMs ?: event.eventTime
                        swipeTotalPathPx = 0f
                        hasLastSwipeSample = false
                        for (i in preSwipeSamples.indices) {
                            val s = preSwipeSamples[i]
                            appendSwipeSample(s.x, s.y, s.timeMs, force = i == 0)
                        }
                        preSwipeSamples.clear()
                        val histCount = event.historySize
                        for (h in 0 until histCount) {
                            appendSwipeSample(
                                event.getHistoricalX(pointerIdx, h),
                                event.getHistoricalY(pointerIdx, h),
                                event.getHistoricalEventTime(h),
                                force = false
                            )
                        }
                        appendSwipeSample(x, y, event.eventTime, force = true)
                        invalidate()
                        return
                    }
                }

                // Non-swipe key rollover tracking (QWERTY/Symbols only — keep numpad tap rock-steady)
                if (!page.isNumpad && (!swipeEnabled || !isSwipeableLetterKey(key.spec))) {
                    if (key.spec.code == KeyCode.CHAR && dist >= dp(16f)) {
                        val nextHit = findKeyAt(x, y)
                        if (nextHit != null && nextHit !== key && nextHit.spec.code == KeyCode.CHAR) {
                            cancelTimers()
                            pressedKey = nextHit
                            pressedKeyRolledOver = true
                            if (showKeyPreview) {
                                updateKeyPreview(nextHit, displayLabelFor(nextHit.spec), accent = false)
                            }
                            invalidate()
                        }
                    }
                }
            }

            GestureMode.LONG_PRESS_SECONDARY, GestureMode.NONE -> Unit
        }
    }

    private fun finishPointerUp(upX: Float, upY: Float, eventTime: Long) {
        cancelTimers()
        val key = pressedKey
        val mode = gestureMode

        val finalPathPx = if (hasLastSwipeSample) {
            swipeTotalPathPx + hypot((upX - lastSwipeSampleX).toDouble(), (upY - lastSwipeSampleY).toDouble()).toFloat()
        } else {
            swipeTotalPathPx
        }
        val startKeyW = swipeStartKeyWidthPx

        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedKey = null
        gestureMode = GestureMode.NONE
        spacebarTrackpad.reset()
        parent?.requestDisallowInterceptTouchEvent(false)
        backspaceHoldWordCount = 0
        swipeStartChar = null
        swipeStartKeyWidthPx = 0f
        swipeTotalPathPx = 0f
        hasLastSwipeSample = false
        preSwipeSamples.clear()
        if (mode != GestureMode.SWIPE_GLIDE) {
            swipeTimedPath.clear()
            swipeWordStartTimeMs = 0L
        }
        overlayView?.clearAll()
        if (mode == GestureMode.SPACE_CURSOR || keyContentAlphaTarget < 1f) {
            animateKeyContentAlpha(1f)
        }

        when (mode) {
            GestureMode.KEY_TAP -> {
                if (key != null) {
                    commitKeyTap(key)
                }
            }
            GestureMode.LONG_PRESS_SECONDARY -> {
                val sec = key?.spec?.secondaryLabel
                if (sec != null) {
                    listener?.onTextKey(sec)
                }
            }
            GestureMode.PUNCT_POPUP -> {
                if (punctSelectedIdx in punctItems.indices) {
                    listener?.onTextKey(punctItems[punctSelectedIdx])
                }
            }
            GestureMode.SWIPE_GLIDE -> {
                // Capture exact lift-off coordinates for visual trail + final word decode
                trailSamples.add(TrailSample(upX, upY, eventTime))
                recordSwipeTimedPoint(upX, upY, eventTime)
                val upNorm = layoutMapper?.mapPixel(upX, upY)
                val finalPath = swipeFlowSplitter.finish(upX, upY, upNorm, spacebarBounds)
                val finalTimedPath = swipeTimedPath.toList()
                swipeTimedPath.clear()
                swipeWordStartTimeMs = 0L
                if (finalPath.size >= 2 &&
                    SwipeActivationPolicy.hasMinimumCommitTravel(
                        totalPathLengthPx = finalPathPx,
                        startKeyWidthPx = startKeyW,
                        density = resources.displayMetrics.density
                    )
                ) {
                    listener?.onSwipeCompleted(finalPath, finalTimedPath)
                }
                postInvalidateOnAnimation()
            }
            GestureMode.SPACE_CURSOR,
            GestureMode.BACKSPACE_REPEAT,
            GestureMode.BACKSPACE_SLIDE_WORD,
            GestureMode.NONE -> Unit
        }
        invalidate()
    }

    private fun commitKeyTap(key: KeyBox) {
        when (key.spec.code) {
            KeyCode.CHAR -> listener?.onTextKey(displayLabelFor(key.spec), buildTapMetrics(key))
            KeyCode.COMMA -> listener?.onTextKey(",", buildTapMetrics(key))
            KeyCode.PERIOD -> listener?.onTextKey(".", buildTapMetrics(key))
            KeyCode.SPACE -> listener?.onSpaceTap()
            KeyCode.ENTER -> listener?.onEnterTap()
            else -> Unit
        }
    }

    private fun buildTapMetrics(key: KeyBox): TapKeyMetrics? {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return null
        val tx = if (pressedKeyRolledOver) lastTouchX else downX
        val ty = if (pressedKeyRolledOver) lastTouchY else downY
        val keyW = key.rect.width().coerceAtLeast(1f)
        val keyH = key.rect.height().coerceAtLeast(1f)
        return TapKeyMetrics(
            nx = (tx / w.toFloat()).coerceIn(0f, 1f),
            ny = (ty / h.toFloat()).coerceIn(0f, 1f),
            dx = (tx - key.rect.centerX()) / keyW,
            dy = (ty - key.rect.centerY()) / keyH,
            eventTimeMs = downTimeMs
        )
    }

    private fun recordSwipeTimedPoint(px: Float, py: Float, timeMs: Long) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (swipeWordStartTimeMs <= 0L) {
            swipeWordStartTimeMs = timeMs
        }
        val dt = (timeMs - swipeWordStartTimeMs).coerceAtLeast(0L)
        swipeTimedPath.add(
            SwipePointLog(
                nx = (px / w.toFloat()).coerceIn(0f, 1f),
                ny = (py / h.toFloat()).coerceIn(0f, 1f),
                dtMs = dt
            )
        )
    }

    private fun activatePunctPopup(key: KeyBox) {
        val choices = key.spec.popupChoices ?: return
        gestureMode = GestureMode.PUNCT_POPUP
        punctItems = choices
        punctDefaultIdx = key.spec.popupDefaultIndex.coerceIn(0, choices.lastIndex)
        punctSelectedIdx = punctDefaultIdx
        punctAnchorDownX = downX
        haptics?.longPress(this)

        val offsetY = computeOverlayOffsetY()
        val colW = (width / 9.4f).coerceIn(dp(36f), dp(46f))
        val popupW = colW * choices.size
        val popupH = (key.rect.height() * 2.15f).coerceAtLeast(dp(92f))

        val desiredLeft = key.rect.centerX() - (punctDefaultIdx + 0.5f) * colW
        val clampedLeft = desiredLeft.coerceIn(dp(6f), (width - popupW - dp(6f)).coerceAtLeast(dp(6f)))
        val bottom = offsetY + key.rect.bottom + dp(2f)
        val top = (bottom - popupH).coerceAtLeast(dp(4f))

        punctPopupRect.set(clampedLeft, top, clampedLeft + popupW, bottom)
        overlayView?.showPunctPopup(
            KeyboardOverlayView.PunctPopupState(
                items = choices,
                selectedIndex = punctSelectedIdx,
                popupRect = RectF(punctPopupRect)
            )
        )
    }

    private fun updatePunctPopupSelection(touchX: Float) {
        if (punctItems.isEmpty()) return
        // SwiftKey-calibrated flick & drag zones relative to initial touch-down X:
        // tiny right flick (>11dp) on '.' immediately picks '?', left flick picks ',', further left picks '!'
        val dx = touchX - punctAnchorDownX
        val deadzone = dp(11f)
        val step = dp(34f)
        val deltaIdx = when {
            dx > deadzone -> 1 + ((dx - deadzone) / step).toInt()
            dx < -deadzone -> -1 - (((-dx) - deadzone) / step).toInt()
            else -> 0
        }
        val idx = (punctDefaultIdx + deltaIdx).coerceIn(0, punctItems.lastIndex)
        if (idx != punctSelectedIdx) {
            punctSelectedIdx = idx
            haptics?.tick(this)
            overlayView?.showPunctPopup(
                KeyboardOverlayView.PunctPopupState(
                    items = punctItems,
                    selectedIndex = punctSelectedIdx,
                    popupRect = RectF(punctPopupRect)
                )
            )
        }
    }

    private fun enterSpaceCursorMode(
        x: Float,
        y: Float,
        initialAxis: SpacebarTrackpadController.Axis = SpacebarTrackpadController.Axis.NONE
    ) {
        gestureMode = GestureMode.SPACE_CURSOR
        pressedKey = null
        overlayView?.clearAll()
        parent?.requestDisallowInterceptTouchEvent(true)
        spacebarTrackpad.begin(x, y, initialAxis = initialAxis)
        animateKeyContentAlpha(0f)
        invalidate()
    }

    private fun animateKeyContentAlpha(target: Float) {
        val clamped = target.coerceIn(0f, 1f)
        if (keyContentAlphaTarget == clamped &&
            (keyContentAlphaAnimator?.isRunning == true || keyContentAlpha == clamped)
        ) {
            return
        }
        keyContentAlphaTarget = clamped
        keyContentAlphaAnimator?.cancel()
        if (!isAttachedToWindow || keyContentAlpha == clamped) {
            keyContentAlpha = clamped
            keyContentAlphaAnimator = null
            invalidate()
            return
        }
        val remainingFraction = abs(clamped - keyContentAlpha).coerceIn(0f, 1f)
        val durationMs = (KEY_CONTENT_FADE_MS * remainingFraction).toLong().coerceAtLeast(16L)
        keyContentAlphaAnimator = ValueAnimator.ofFloat(keyContentAlpha, clamped).apply {
            duration = durationMs
            addUpdateListener { anim ->
                keyContentAlpha = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stepSpacebarCursor(touchX: Float, touchY: Float) {
        val delta = spacebarTrackpad.onMove(
            xPx = touchX,
            yPx = touchY,
            density = resources.displayMetrics.density
        )
        if (delta.hasMovement) {
            dispatchCursorStepDelta(delta)
        }
    }

    private fun dispatchCursorStepDelta(delta: SpacebarTrackpadController.StepDelta) {
        if (delta.horizontalSteps != 0) {
            val dir = if (delta.horizontalSteps > 0) 1 else -1
            repeat(abs(delta.horizontalSteps)) {
                listener?.onCursorStep(dir)
            }
        }
        if (delta.verticalSteps != 0) {
            val dir = if (delta.verticalSteps > 0) 1 else -1
            repeat(abs(delta.verticalSteps)) {
                listener?.onCursorVerticalStep(dir)
            }
        }
        if (delta.hasMovement) {
            haptics?.tick(this)
        }
    }

    private fun updateKeyPreview(key: KeyBox, label: String, accent: Boolean) {
        val ov = overlayView ?: return
        val offsetY = computeOverlayOffsetY()
        ov.showKeyPreview(
            KeyboardOverlayView.KeyPreviewState(
                label = label,
                anchorCenterX = key.rect.centerX(),
                anchorTopY = offsetY + key.rect.top,
                keyWidth = key.rect.width(),
                keyHeight = key.rect.height(),
                isAccent = accent
            )
        )
    }

    private fun computeOverlayOffsetY(): Float {
        val ov = overlayView ?: return 0f
        val myLoc = IntArray(2)
        val ovLoc = IntArray(2)
        getLocationInWindow(myLoc)
        ov.getLocationInWindow(ovLoc)
        return (myLoc[1] - ovLoc[1]).toFloat()
    }

    private fun appendSwipeSample(px: Float, py: Float, timeMs: Long, force: Boolean) {
        if (layoutMapper == null && width > 0 && height > 0 && page == KeyboardPage.QWERTY) {
            layoutKeys(width, height)
        }
        // Dedupe dense 120Hz micro-jitter samples so the Bezier spine stays silky smooth
        val minStepPx = dp(3.5f)
        if (!force && trailSamples.isNotEmpty()) {
            val prev = trailSamples[trailSamples.lastIndex]
            val d = hypot((px - prev.x).toDouble(), (py - prev.y).toDouble()).toFloat()
            if (d < minStepPx) return
        }
        if (hasLastSwipeSample) {
            swipeTotalPathPx += hypot((px - lastSwipeSampleX).toDouble(), (py - lastSwipeSampleY).toDouble()).toFloat()
        }
        lastSwipeSampleX = px
        lastSwipeSampleY = py
        hasLastSwipeSample = true
        trailSamples.add(TrailSample(px, py, timeMs))

        val mapper = layoutMapper
        if (mapper != null) {
            val normPt = mapper.mapPixel(px, py)
            when (val action = swipeFlowSplitter.onSample(px, py, normPt, spacebarBounds)) {
                is SwipeSpacebarFlowSplitter.Action.WordBoundary -> {
                    val boundaryTimed = swipeTimedPath.toList()
                    swipeTimedPath.clear()
                    swipeWordStartTimeMs = timeMs
                    recordSwipeTimedPoint(px, py, timeMs)
                    haptics?.tick(this)
                    listener?.onSwipeWordBoundary(action.completedWordPath, boundaryTimed)
                }
                SwipeSpacebarFlowSplitter.Action.Continue -> {
                    recordSwipeTimedPoint(px, py, timeMs)
                }
            }
        }
    }

    private fun isSwipeableLetterKey(spec: KeySpec): Boolean {
        return spec.code == KeyCode.CHAR &&
            spec.primaryLabel.length == 1 &&
            spec.primaryLabel[0] in 'a'..'z'
    }

    private fun displayLabelFor(spec: KeySpec): String {
        if (page == KeyboardPage.QWERTY &&
            spec.code == KeyCode.CHAR &&
            spec.primaryLabel.length == 1 &&
            spec.primaryLabel[0].isLetter()
        ) {
            return if (shiftState != ShiftState.OFF) {
                spec.primaryLabel.uppercase()
            } else {
                spec.primaryLabel.lowercase()
            }
        }
        return spec.primaryLabel
    }

    private fun findKeyAt(x: Float, y: Float): KeyBox? {
        val raw = findRawKeyAt(x, y) ?: return null
        val cal = touchCalibrator
        // Only re-resolve between letter keys: modifiers, space and the number row keep plain hitboxes.
        if (cal == null || !cal.enabled || letterCellChars.isEmpty() || !isSwipeableLetterKey(raw.spec)) {
            return raw
        }
        val idx = cal.resolveLetterCell(
            x = x,
            y = y,
            chars = letterCellChars,
            centerX = letterCellCx,
            centerY = letterCellCy,
            keyW = letterKeyW,
            keyH = letterKeyH,
            halfSlotW = letterHalfSlotW,
            halfPitchH = letterHalfPitchH
        )
        return if (idx in letterCellBoxes.indices) letterCellBoxes[idx] else raw
    }

    private fun findRawKeyAt(x: Float, y: Float): KeyBox? {
        for (box in keyBoxes) {
            if (box.rect.contains(x, y)) return box
        }
        var best: KeyBox? = null
        var bestDist = Float.POSITIVE_INFINITY
        for (box in keyBoxes) {
            val cx = x.coerceIn(box.rect.left, box.rect.right)
            val cy = y.coerceIn(box.rect.top, box.rect.bottom)
            val d = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
            if (d < bestDist) {
                bestDist = d
                best = box
            }
        }
        return best
    }

    private fun cancelTimers() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(backspaceRepeatRunnable)
    }

    override fun onDetachedFromWindow() {
        cancelTimers()
        keyContentAlphaAnimator?.cancel()
        keyContentAlphaAnimator = null
        keyContentAlpha = 1f
        keyContentAlphaTarget = 1f
        super.onDetachedFromWindow()
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    companion object {
        private const val DOUBLE_TAP_MS = 320L
        private const val TRAIL_FADE_MS = 220L
        private const val MAX_SPINE_PTS = 320
        private const val MAX_PRE_SWIPE_SAMPLES = 32
        private const val BACKSPACE_HOLD_INITIAL_DELAY_MS = 500L
        private const val KEY_CONTENT_FADE_MS = 120L
    }
}
