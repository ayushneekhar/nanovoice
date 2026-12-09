package com.nanovoice.app.ime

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
import com.nanovoice.app.keyboard.swipe.QwertyGeometry
import com.nanovoice.app.keyboard.swipe.SwipePoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Custom Canvas-rendered Microsoft SwiftKey keyboard view with:
 * - Exact SwiftKey key geometry, dark OLED/charcoal palette, and indented home row
 * - Multi-touch fast rollover tap typing
 * - Long-press `.` and `,` exact 4-key SwiftKey popup (`!  ,  .  ?`) with slide-to-select
 * - Long-press letter keys for secondary symbols (`@ # $ % & - + ( ) /` etc.)
 * - Hold & slide Spacebar for smooth cursor repositioning with per-character tick haptics
 * - Hold-to-repeat Backspace + slide-left-from-Backspace to delete whole words
 * - Smooth fading mint Canvas trail for Swipe-to-Type (Glide Typing)
 */
class SwiftKeyKeyboardView(context: Context) : View(context) {

    interface Listener {
        fun onTextKey(text: String)
        fun onBackspaceTap()
        fun onBackspaceWordDelete()
        fun onSpaceTap()
        fun onEnterTap()
        fun onShiftTap()
        fun onShiftDoubleTap()
        fun onEmojiToggle()
        fun onCursorStep(delta: Int)
        fun onSwipeCompleted(normalizedPath: List<SwipePoint>)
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

    // Bounding geometry of QWERTY letter rows for accurate pixel -> QwertyGeometry normalization
    private var qwertyLeftX = 0f
    private var qwertyColWidth = 1f
    private var qwertyRow0CenterY = 0f
    private var qwertyRowStepY = 1f

    private val handler = Handler(Looper.getMainLooper())

    // Active pointer state
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var pressedKey: KeyBox? = null
    private var downX = 0f
    private var downY = 0f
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

    // Spacebar cursor scrubbing state
    private var spaceAnchorX = 0f
    private var spaceAccumDx = 0f

    // Backspace repeat & slide-delete state
    private var backspaceRepeatCount = 0
    private var backspaceSlideAnchorX = 0f
    private var backspaceSlideAccumDx = 0f

    // Swipe-to-type trail + raw normalized path
    private val trailSamples = ArrayList<TrailSample>(128)
    private val swipeNormPath = ArrayList<SwipePoint>(128)
    private var swipeAnimatingFade = false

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
    private val spaceTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.TEXT_MUTED
        textAlign = Paint.Align.CENTER
        textSize = sp(11.5f)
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
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = KeyboardTheme.ACCENT
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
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
                gestureMode = GestureMode.SPACE_CURSOR
                spaceAnchorX = downX
                spaceAccumDx = 0f
                haptics?.tick()
                invalidate()
            }
            key.spec.secondaryLabel != null -> {
                gestureMode = GestureMode.LONG_PRESS_SECONDARY
                haptics?.longPress()
                updateKeyPreview(key, key.spec.secondaryLabel, accent = true)
                invalidate()
            }
        }
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (gestureMode != GestureMode.BACKSPACE_REPEAT) return
            backspaceRepeatCount++
            listener?.onBackspaceTap()
            haptics?.tick()
            val delay = if (backspaceRepeatCount > 10) 45L else 70L
            handler.postDelayed(this, delay)
        }
    }

    init {
        rebuildLayout()
    }

    fun resetPageToQwerty() {
        page = KeyboardPage.QWERTY
    }

    fun cancelActiveGestures() {
        cancelTimers()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedKey = null
        gestureMode = GestureMode.NONE
        overlayView?.clearAll()
        trailSamples.clear()
        swipeNormPath.clear()
        invalidate()
    }

    private fun rebuildLayout() {
        rows = KeyboardLayoutModel.buildRows(page, showNumberRow)
        if (width > 0 && height > 0) {
            layoutKeys(width, height)
        }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val rowCount = rows.size.coerceAtLeast(4)
        // Exact SwiftKey proportions: ~49dp per letter row, slightly taller comfort on tall OLED phones
        val rowH = if (rowCount >= 5) dp(49.5f) else dp(54f)
        val totalH = (rowCount * rowH + dp(12f)).toInt()
        setMeasuredDimension(w, totalH)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys(w, h)
    }

    private fun layoutKeys(w: Int, h: Int) {
        keyBoxes.clear()
        if (w <= 0 || h <= 0 || rows.isEmpty()) return

        val padH = dp(3.5f)
        val padTop = dp(5f)
        val padBottom = dp(7f)
        val hGap = dp(4.5f)
        val vGap = dp(8f)

        val usableW = w - padH * 2f
        val usableH = h - padTop - padBottom
        val rowCount = rows.size
        val rowH = (usableH - vGap * (rowCount - 1)) / rowCount

        val letterRowStartIdx = if (page == KeyboardPage.QWERTY && showNumberRow) 1 else 0
        qwertyLeftX = padH
        qwertyColWidth = usableW / 10f
        qwertyRowStepY = rowH + vGap

        for (rIdx in rows.indices) {
            val row = rows[rIdx]
            val top = padTop + rIdx * (rowH + vGap)
            val bottom = top + rowH

            // Check if this is the 9-key home row (indented 0.5 key on left & right like SwiftKey)
            val isIndented9KeyRow = row.size == 9 && row.all { !it.isModifier }
            val totalWeight = if (isIndented9KeyRow) 10f else row.sumOf { it.weight.toDouble() }.toFloat()
            val rowStartOffset = if (isIndented9KeyRow) usableW * (0.5f / 10f) else 0f

            if (page == KeyboardPage.QWERTY && rIdx == letterRowStartIdx) {
                qwertyRow0CenterY = (top + bottom) / 2f
            }

            var x = padH + rowStartOffset
            for (kIdx in row.indices) {
                val spec = row[kIdx]
                val slotW = usableW * (spec.weight / totalWeight)
                val left = x + hGap / 2f
                val right = x + slotW - hGap / 2f
                keyBoxes.add(KeyBox(spec, RectF(left, top, right, bottom), rIdx))
                x += slotW
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val radius = dp(6.5f)
        for (box in keyBoxes) {
            val isPressed = (box === pressedKey && gestureMode != GestureMode.SWIPE_GLIDE)
            val spec = box.spec
            val rect = box.rect

            keyPaint.color = when {
                spec.code == KeyCode.SPACE -> {
                    if (isPressed || gestureMode == GestureMode.SPACE_CURSOR) {
                        KeyboardTheme.SPACE_BG_PRESSED
                    } else {
                        KeyboardTheme.SPACE_BG
                    }
                }
                spec.isModifier -> {
                    if (isPressed) KeyboardTheme.KEY_MOD_BG_PRESSED else KeyboardTheme.KEY_MOD_BG
                }
                else -> {
                    if (isPressed) KeyboardTheme.KEY_BG_PRESSED else KeyboardTheme.KEY_BG
                }
            }
            canvas.drawRoundRect(rect, radius, radius, keyPaint)

            when (spec.code) {
                KeyCode.SHIFT -> drawShiftIcon(canvas, rect)
                KeyCode.BACKSPACE -> drawBackspaceIcon(canvas, rect)
                KeyCode.EMOJI -> drawEmojiIcon(canvas, rect)
                KeyCode.ENTER -> drawEnterIcon(canvas, rect)
                KeyCode.SPACE -> drawSpaceLabel(canvas, rect)
                else -> drawTextKey(canvas, box)
            }
        }

        // Draw smooth fading Swipe-to-Type ribbon trail
        drawSwipeTrail(canvas)
    }

    private fun drawTextKey(canvas: Canvas, box: KeyBox) {
        val spec = box.spec
        val rect = box.rect
        val label = displayLabelFor(spec)

        val isSmallText = label.length >= 2 || spec.isModifier && spec.code != KeyCode.COMMA && spec.code != KeyCode.PERIOD
        keyTextPaint.textSize = when {
            isSmallText -> sp(15f)
            spec.code == KeyCode.COMMA || spec.code == KeyCode.PERIOD -> sp(23f)
            else -> sp(22.5f)
        }
        keyTextPaint.color = KeyboardTheme.TEXT_PRIMARY

        val fm = keyTextPaint.fontMetrics
        val yOffset = if (spec.hintTopLabel != null) dp(4f) else 0f
        val cy = rect.centerY() + yOffset - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, rect.centerX(), cy, keyTextPaint)

        // Exact SwiftKey `!?` hint centered above `.`
        val hintTop = spec.hintTopLabel
        if (hintTop != null) {
            hintTextPaint.textAlign = Paint.Align.CENTER
            hintTextPaint.textSize = sp(10f)
            hintTextPaint.color = KeyboardTheme.TEXT_SECONDARY
            canvas.drawText(hintTop, rect.centerX(), rect.top + dp(13f), hintTextPaint)
        } else if (spec.secondaryLabel != null && page == KeyboardPage.QWERTY) {
            // Subtle top-right secondary symbol hint
            hintTextPaint.textAlign = Paint.Align.RIGHT
            hintTextPaint.textSize = sp(8.8f)
            hintTextPaint.color = KeyboardTheme.TEXT_HINT
            canvas.drawText(spec.secondaryLabel, rect.right - dp(3.5f), rect.top + dp(10.5f), hintTextPaint)
        }
    }

    private fun drawSpaceLabel(canvas: Canvas, rect: RectF) {
        val fm = spaceTextPaint.fontMetrics
        val cy = rect.centerY() - (fm.ascent + fm.descent) / 2f
        if (gestureMode == GestureMode.SPACE_CURSOR) {
            spaceTextPaint.color = KeyboardTheme.ACCENT
            canvas.drawText("◀   Move cursor   ▶", rect.centerX(), cy, spaceTextPaint)
        } else {
            spaceTextPaint.color = KeyboardTheme.TEXT_MUTED
            canvas.drawText("NanoVoice", rect.centerX(), cy, spaceTextPaint)
        }
    }

    private fun drawShiftIcon(canvas: Canvas, rect: RectF) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val s = dp(9.5f)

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
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            ShiftState.SHIFTED -> {
                iconFillPaint.color = KeyboardTheme.TEXT_PRIMARY
                canvas.drawPath(iconPath, iconFillPaint)
            }
            ShiftState.CAPS_LOCK -> {
                iconFillPaint.color = KeyboardTheme.ACCENT
                canvas.drawPath(iconPath, iconFillPaint)
                // Underline bar for Caps Lock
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

    private fun drawBackspaceIcon(canvas: Canvas, rect: RectF) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val w = dp(11.5f)
        val h = dp(7.8f)

        val tint = if (gestureMode == GestureMode.BACKSPACE_SLIDE_WORD) {
            KeyboardTheme.RECORDING_RED
        } else {
            KeyboardTheme.TEXT_PRIMARY
        }
        iconStrokePaint.color = tint

        iconPath.reset()
        iconPath.moveTo(cx - w, cy)
        iconPath.lineTo(cx - w * 0.42f, cy - h)
        iconPath.lineTo(cx + w * 0.92f, cy - h)
        iconPath.lineTo(cx + w * 0.92f, cy + h)
        iconPath.lineTo(cx - w * 0.42f, cy + h)
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)

        // X inside backspace outline
        val xr = dp(3.3f)
        val xCx = cx + dp(2.2f)
        canvas.drawLine(xCx - xr, cy - xr, xCx + xr, cy + xr, iconStrokePaint)
        canvas.drawLine(xCx + xr, cy - xr, xCx - xr, cy + xr, iconStrokePaint)
    }

    private fun drawEmojiIcon(canvas: Canvas, rect: RectF) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = dp(9.5f)
        iconStrokePaint.color = KeyboardTheme.TEXT_PRIMARY
        iconFillPaint.color = KeyboardTheme.TEXT_PRIMARY

        canvas.drawCircle(cx, cy, r, iconStrokePaint)
        canvas.drawCircle(cx - r * 0.34f, cy - r * 0.22f, dp(1.35f), iconFillPaint)
        canvas.drawCircle(cx + r * 0.34f, cy - r * 0.22f, dp(1.35f), iconFillPaint)

        val arcRect = RectF(cx - r * 0.52f, cy - r * 0.40f, cx + r * 0.52f, cy + r * 0.55f)
        canvas.drawArc(arcRect, 20f, 140f, false, iconStrokePaint)
    }

    private fun drawEnterIcon(canvas: Canvas, rect: RectF) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        iconStrokePaint.color = KeyboardTheme.TEXT_PRIMARY
        iconFillPaint.color = KeyboardTheme.TEXT_PRIMARY

        when (enterAction) {
            EnterAction.SEARCH -> {
                val r = dp(6.8f)
                val ox = cx - dp(2f)
                val oy = cy - dp(2f)
                canvas.drawCircle(ox, oy, r, iconStrokePaint)
                canvas.drawLine(ox + r * 0.72f, oy + r * 0.72f, ox + r * 1.48f, oy + r * 1.48f, iconStrokePaint)
            }
            EnterAction.SEND -> {
                val s = dp(9.5f)
                iconPath.reset()
                iconPath.moveTo(cx - s, cy - s * 0.8f)
                iconPath.lineTo(cx + s, cy)
                iconPath.lineTo(cx - s, cy + s * 0.8f)
                iconPath.lineTo(cx - s * 0.55f, cy)
                iconPath.close()
                iconFillPaint.color = KeyboardTheme.ACCENT
                canvas.drawPath(iconPath, iconFillPaint)
            }
            EnterAction.DONE -> {
                val s = dp(9f)
                iconPath.reset()
                iconPath.moveTo(cx - s * 0.85f, cy + dp(1f))
                iconPath.lineTo(cx - s * 0.15f, cy + s * 0.75f)
                iconPath.lineTo(cx + s * 0.95f, cy - s * 0.65f)
                iconStrokePaint.color = KeyboardTheme.ACCENT
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterAction.GO, EnterAction.NEXT -> {
                val s = dp(8.5f)
                canvas.drawLine(cx - s, cy, cx + s, cy, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx + s * 0.35f, cy - s * 0.65f)
                iconPath.lineTo(cx + s, cy)
                iconPath.lineTo(cx + s * 0.35f, cy + s * 0.65f)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterAction.NEWLINE -> {
                // Classic SwiftKey return arrow (down then left with arrowhead)
                val w = dp(9.5f)
                val h = dp(5.2f)
                iconPath.reset()
                iconPath.moveTo(cx + w * 0.85f, cy - h)
                iconPath.lineTo(cx + w * 0.85f, cy + h * 0.4f)
                iconPath.lineTo(cx - w * 0.75f, cy + h * 0.4f)
                canvas.drawPath(iconPath, iconStrokePaint)

                iconPath.reset()
                iconPath.moveTo(cx - w * 0.25f, cy + h * 0.4f - dp(4.5f))
                iconPath.lineTo(cx - w * 0.85f, cy + h * 0.4f)
                iconPath.lineTo(cx - w * 0.25f, cy + h * 0.4f + dp(4.5f))
                canvas.drawPath(iconPath, iconStrokePaint)
            }
        }
    }

    private fun drawSwipeTrail(canvas: Canvas) {
        if (trailSamples.size < 2) {
            swipeAnimatingFade = false
            return
        }
        val now = SystemClock.uptimeMillis()
        // Prune samples older than TRAIL_FADE_MS
        while (trailSamples.isNotEmpty() && now - trailSamples[0].timeMs > TRAIL_FADE_MS) {
            trailSamples.removeAt(0)
        }
        if (trailSamples.size < 2) {
            swipeAnimatingFade = false
            return
        }

        val maxW = dp(7.5f)
        for (i in 1 until trailSamples.size) {
            val p0 = trailSamples[i - 1]
            val p1 = trailSamples[i]
            val age = (now - p1.timeMs).coerceIn(0L, TRAIL_FADE_MS).toFloat()
            val life = 1f - age / TRAIL_FADE_MS.toFloat()
            val posFrac = i.toFloat() / trailSamples.size.toFloat()
            val alpha = (life * posFrac * 220f).toInt().coerceIn(0, 220)
            val stroke = (maxW * life * (0.25f + 0.75f * posFrac)).coerceAtLeast(dp(1.2f))

            trailPaint.alpha = alpha
            trailPaint.strokeWidth = stroke
            canvas.drawLine(p0.x, p0.y, p1.x, p1.y, trailPaint)
        }

        // Continue smooth fade animation on 60/120Hz vsync
        swipeAnimatingFade = true
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val actionMasked = event.actionMasked
        val actionIndex = event.actionIndex

        when (actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val id = event.getPointerId(0)
                startPointerDown(id, event.x, event.y)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // Fast multi-finger roll-over: commit the first finger's tap immediately when a 2nd finger lands!
                if (gestureMode == GestureMode.KEY_TAP && pressedKey != null) {
                    commitKeyTap(pressedKey!!)
                    cancelTimers()
                    overlayView?.clearAll()
                }
                val id = event.getPointerId(actionIndex)
                startPointerDown(id, event.getX(actionIndex), event.getY(actionIndex))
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
                    finishPointerUp()
                }
            }

            MotionEvent.ACTION_UP -> {
                val id = event.getPointerId(actionIndex)
                if (id == activePointerId) {
                    finishPointerUp()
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

    private fun startPointerDown(pointerId: Int, x: Float, y: Float) {
        cancelTimers()
        activePointerId = pointerId
        downX = x
        downY = y

        val hit = findKeyAt(x, y)
        pressedKey = hit
        if (hit == null) {
            gestureMode = GestureMode.NONE
            invalidate()
            return
        }

        haptics?.tap()

        when (hit.spec.code) {
            KeyCode.BACKSPACE -> {
                gestureMode = GestureMode.BACKSPACE_REPEAT
                backspaceRepeatCount = 0
                backspaceSlideAnchorX = x
                backspaceSlideAccumDx = 0f
                listener?.onBackspaceTap()
                handler.postDelayed(backspaceRepeatRunnable, max(320L, longPressDelayMs + 60L))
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
                spaceAnchorX = x
                spaceAccumDx = 0f
                handler.postDelayed(longPressRunnable, longPressDelayMs)
            }
            KeyCode.PERIOD, KeyCode.COMMA -> {
                gestureMode = GestureMode.KEY_TAP
                handler.postDelayed(longPressRunnable, longPressDelayMs)
            }
            else -> {
                gestureMode = GestureMode.KEY_TAP
                if (showKeyPreview && hit.spec.code == KeyCode.CHAR) {
                    updateKeyPreview(hit, displayLabelFor(hit.spec), accent = false)
                }
                if (hit.spec.secondaryLabel != null) {
                    handler.postDelayed(longPressRunnable, longPressDelayMs)
                }
                if (swipeEnabled && isSwipeableLetterKey(hit.spec)) {
                    swipeNormPath.clear()
                    trailSamples.clear()
                    appendSwipeSample(x, y, SystemClock.uptimeMillis())
                }
            }
        }
        invalidate()
    }

    private fun handlePointerMove(event: MotionEvent, pointerIdx: Int) {
        val x = event.getX(pointerIdx)
        val y = event.getY(pointerIdx)
        val dx = x - downX
        val dy = y - downY

        when (gestureMode) {
            GestureMode.PUNCT_POPUP -> {
                updatePunctPopupSelection(x)
            }

            GestureMode.SPACE_CURSOR -> {
                stepSpacebarCursor(x)
            }

            GestureMode.BACKSPACE_REPEAT -> {
                // Slide left from Backspace past threshold -> switch into smooth Word-Delete slide mode!
                if (x - backspaceSlideAnchorX < -dp(24f)) {
                    handler.removeCallbacks(backspaceRepeatRunnable)
                    gestureMode = GestureMode.BACKSPACE_SLIDE_WORD
                    backspaceSlideAccumDx = x - backspaceSlideAnchorX
                    listener?.onBackspaceWordDelete()
                    haptics?.longPress()
                    backspaceSlideAnchorX = x
                    invalidate()
                }
            }

            GestureMode.BACKSPACE_SLIDE_WORD -> {
                val delta = x - backspaceSlideAnchorX
                if (delta <= -dp(30f)) {
                    listener?.onBackspaceWordDelete()
                    haptics?.tick()
                    backspaceSlideAnchorX = x
                }
            }

            GestureMode.SWIPE_GLIDE -> {
                val histCount = event.historySize
                for (h in 0 until histCount) {
                    appendSwipeSample(
                        event.getHistoricalX(pointerIdx, h),
                        event.getHistoricalY(pointerIdx, h),
                        event.getHistoricalEventTime(h)
                    )
                }
                appendSwipeSample(x, y, event.eventTime)
                invalidate()
            }

            GestureMode.KEY_TAP -> {
                val key = pressedKey ?: return

                // Spacebar immediate horizontal slide -> cursor scrub mode
                if (key.spec.code == KeyCode.SPACE && abs(dx) >= dp(14f)) {
                    cancelTimers()
                    gestureMode = GestureMode.SPACE_CURSOR
                    spaceAnchorX = x
                    spaceAccumDx = 0f
                    listener?.onCursorStep(if (dx > 0f) 1 else -1)
                    haptics?.tick()
                    invalidate()
                    return
                }

                // Start Swipe-to-Type glide when dragging past touch slop from a QWERTY letter key
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (swipeEnabled &&
                    page == KeyboardPage.QWERTY &&
                    isSwipeableLetterKey(key.spec) &&
                    dist >= dp(18f)
                ) {
                    cancelTimers()
                    overlayView?.clearAll()
                    gestureMode = GestureMode.SWIPE_GLIDE
                    pressedKey = null
                    appendSwipeSample(x, y, event.eventTime)
                    invalidate()
                    return
                }

                // If user slid off a non-swipe key to a neighboring key before lifting, track it smoothly
                if (!swipeEnabled || !isSwipeableLetterKey(key.spec)) {
                    if (key.spec.code == KeyCode.CHAR && dist >= dp(16f)) {
                        val nextHit = findKeyAt(x, y)
                        if (nextHit != null && nextHit !== key && nextHit.spec.code == KeyCode.CHAR) {
                            cancelTimers()
                            pressedKey = nextHit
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

    private fun finishPointerUp() {
        cancelTimers()
        val key = pressedKey
        val mode = gestureMode

        activePointerId = MotionEvent.INVALID_POINTER_ID
        pressedKey = null
        gestureMode = GestureMode.NONE
        overlayView?.clearAll()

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
                if (swipeNormPath.size >= 2) {
                    listener?.onSwipeCompleted(swipeNormPath.toList())
                }
                swipeNormPath.clear()
                // Let trail finish fading out naturally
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
            KeyCode.CHAR -> listener?.onTextKey(displayLabelFor(key.spec))
            KeyCode.COMMA -> listener?.onTextKey(",")
            KeyCode.PERIOD -> listener?.onTextKey(".")
            KeyCode.SPACE -> listener?.onSpaceTap()
            KeyCode.ENTER -> listener?.onEnterTap()
            else -> Unit
        }
    }

    private fun activatePunctPopup(key: KeyBox) {
        val choices = key.spec.popupChoices ?: return
        gestureMode = GestureMode.PUNCT_POPUP
        punctItems = choices
        punctSelectedIdx = key.spec.popupDefaultIndex.coerceIn(0, choices.lastIndex)
        haptics?.longPress()

        // Position exact SwiftKey 4-key popup anchored over `.` or `,`, rising up above Row 3
        val offsetY = computeOverlayOffsetY()
        val colW = (width / 9.2f).coerceIn(dp(38f), dp(48f))
        val popupW = colW * choices.size
        val popupH = (key.rect.height() * 2.15f).coerceAtLeast(dp(100f))

        // Align default selected column directly over the anchor key's center!
        val desiredLeft = key.rect.centerX() - (punctSelectedIdx + 0.5f) * colW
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
        if (punctItems.isEmpty() || punctPopupRect.width() <= 0f) return
        val rel = ((touchX - punctPopupRect.left) / punctPopupRect.width()).coerceIn(0f, 0.9999f)
        val idx = (rel * punctItems.size).toInt().coerceIn(0, punctItems.lastIndex)
        if (idx != punctSelectedIdx) {
            punctSelectedIdx = idx
            haptics?.tick()
            overlayView?.showPunctPopup(
                KeyboardOverlayView.PunctPopupState(
                    items = punctItems,
                    selectedIndex = punctSelectedIdx,
                    popupRect = RectF(punctPopupRect)
                )
            )
        }
    }

    private fun stepSpacebarCursor(touchX: Float) {
        val stepPx = dp(11.5f)
        val dx = touchX - spaceAnchorX
        spaceAccumDx += dx
        spaceAnchorX = touchX

        var steps = 0
        while (spaceAccumDx >= stepPx) {
            spaceAccumDx -= stepPx
            steps++
        }
        while (spaceAccumDx <= -stepPx) {
            spaceAccumDx += stepPx
            steps--
        }
        if (steps != 0) {
            val dir = if (steps > 0) 1 else -1
            repeat(abs(steps)) {
                listener?.onCursorStep(dir)
            }
            haptics?.tick()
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

    private fun appendSwipeSample(px: Float, py: Float, timeMs: Long) {
        trailSamples.add(TrailSample(px, py, timeMs))
        // Convert screen pixel to normalized QwertyGeometry coordinate space
        val nx = (px - qwertyLeftX) / qwertyColWidth.coerceAtLeast(1f)
        val ny = ((py - qwertyRow0CenterY) / qwertyRowStepY.coerceAtLeast(1f)) * QwertyGeometry.ROW_STEP
        swipeNormPath.add(SwipePoint(nx, ny))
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
        for (box in keyBoxes) {
            if (box.rect.contains(x, y)) return box
        }
        // Nearest key fallback for taps in the tiny 4dp gap between keys!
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
        super.onDetachedFromWindow()
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    companion object {
        private const val DOUBLE_TAP_MS = 320L
        private const val TRAIL_FADE_MS = 280L
    }
}
