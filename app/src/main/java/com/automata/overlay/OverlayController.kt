package com.automata.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.automata.core.Phase
import com.automata.service.Status
import kotlin.math.abs

/** What the user can press on the action bar. */
enum class BarAction { TALK, TYPE, OPEN, PAUSE, RESUME, STOP, CANCEL, ALLOW, HIDE }

/**
 * Everything Automata draws over other apps:
 *  - the action bar, a floating strip near the bottom with at most three buttons, always the
 *    three that make sense right now;
 *  - the message toast at the top, where the agent says what it heard, what it is doing and
 *    how it ended, and where it asks before a risky step;
 *  - the cursor that shows where an action lands, and the text field for typed requests.
 *
 * The windows use TYPE_ACCESSIBILITY_OVERLAY, which an accessibility service may add without the
 * separate "display over other apps" permission. Call from the main thread only.
 */
@SuppressLint("ClickableViewAccessibility")
class OverlayController(
    private val service: AccessibilityService,
    private val onAction: (BarAction) -> Unit,
) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val density = service.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private var micOn = false
    private var paused = false
    private var phase = Phase.IDLE
    private var lastText = ""
    private var question: ((Boolean) -> Unit)? = null
    private var asking = false
    private var countdown: Runnable? = null
    private var allowLabel = "Allow"

    // ---- action bar ----

    private val barParams = params(WRAP, WRAP, touchable = true).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = dp(BAR_BOTTOM_DP)
    }

    /** The strip itself. A press is a button's; a vertical slide moves the strip out of the way. */
    private val bar = object : LinearLayout(service) {
        private val slop = ViewConfiguration.get(service).scaledTouchSlop
        private var downY = 0f
        private var startY = 0
        private var dragging = false

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    startY = barParams.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> if (abs(e.rawY - downY) > slop) dragging = true
            }
            return dragging
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_MOVE && dragging) {
                // Gravity is bottom, so moving the finger down makes the offset smaller.
                val max = service.resources.displayMetrics.heightPixels - height - dp(40)
                barParams.y = (startY - (e.rawY - downY).toInt()).coerceIn(dp(8), max)
                // Where the user puts it is where it belongs; it only leaves to clear a text field.
                homeY = barParams.y
                wm.updateViewLayout(this, barParams)
            }
            return true
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = rounded(PANEL, 34)
    }

    private class Slot(val root: LinearLayout, val icon: GlyphView, val label: TextView)

    private val slots = List(MAX_BUTTONS) {
        val icon = GlyphView(service)
        val label = TextView(service).apply {
            setTextColor(0xE6FFFFFF.toInt())
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 1
        }
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), 0, dp(6), 0)
            minimumWidth = dp(74)
            addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(label, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) })
        }
        bar.addView(root)
        Slot(root, icon, label)
    }

    // A small cross at the end of the bar puts the whole bar away. Only offered when nothing is
    // going on: with a request running the bar is the only way to stop it.
    private val closeButton = GlyphView(service).apply {
        glyph = Glyph.CANCEL
        alpha = 0.55f
        contentDescription = "Hide the Automata bar. Open the Automata app to bring it back."
        setPadding(dp(4), dp(4), dp(4), dp(4))
        setOnClickListener { onAction(BarAction.HIDE) }
        bar.addView(this, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(2) })
    }

    private class Button(val action: BarAction, val glyph: Glyph, val label: String, val disc: Int)

    /** The buttons for this moment, most likely first. Never more than [MAX_BUTTONS]. */
    private fun buttons(): List<Button> {
        val talk = Button(BarAction.TALK, Glyph.MIC, if (micOn) "Listening" else "Talk", if (micOn) GREEN else GREY)
        val type = Button(BarAction.TYPE, Glyph.KEYBOARD, "Type", GREY)
        val stop = Button(BarAction.STOP, Glyph.STOP, "Stop", RED)
        return when {
            question != null -> listOf(
                Button(BarAction.CANCEL, Glyph.CANCEL, "Cancel", GREY),
                Button(BarAction.ALLOW, Glyph.ALLOW, allowLabel, GREEN),
            )
            // The agent asked something: the two ways to answer, and the way out.
            asking -> listOf(talk, type, stop)
            paused -> listOf(Button(BarAction.RESUME, Glyph.PLAY, "Resume", BLUE), stop, type)
            phase == Phase.THINKING || phase == Phase.WORKING ->
                listOf(Button(BarAction.PAUSE, Glyph.PAUSE, "Pause", GREY), stop, talk)
            else -> listOf(talk, type, Button(BarAction.OPEN, Glyph.HOME, "Open", GREY))
        }
    }

    private fun paintBar() {
        val wanted = buttons()
        closeButton.visibility = if (wanted.any { it.action == BarAction.OPEN } && !micOn) View.VISIBLE else View.GONE
        slots.forEachIndexed { i, slot ->
            val b = wanted.getOrNull(i)
            slot.root.visibility = if (b == null) View.GONE else View.VISIBLE
            if (b == null) return@forEachIndexed
            slot.icon.glyph = b.glyph
            slot.icon.disc = b.disc
            slot.icon.live = b.action == BarAction.TALK && micOn
            slot.label.text = b.label
            slot.root.contentDescription = b.label
            slot.root.setOnClickListener {
                it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                press(b.action)
            }
        }
    }

    private fun press(action: BarAction) {
        when (action) {
            BarAction.CANCEL -> answer(false)
            BarAction.ALLOW -> answer(true)
            else -> onAction(action)
        }
    }

    // ---- message toast ----

    // Two lines with two jobs. The top one is the request and stays put for as long as it runs;
    // the bottom one is what is happening to it right now and changes with every step. One line
    // doing both made the request and its steps take turns, which read as the task changing.
    private var task = ""
    private val toastIcon = GlyphView(service)
    private val toastTitle = TextView(service).apply {
        setTextColor(0xA6FFFFFF.toInt())
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        letterSpacing = 0.02f
        visibility = View.GONE
    }
    private val toastText = TextView(service).apply {
        setTextColor(Color.WHITE)
        textSize = 15f
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.END
    }
    private val toast = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(11), dp(18), dp(12))
        background = rounded(PANEL, 22)
        addView(toastIcon, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) })
        addView(
            LinearLayout(service).apply {
                orientation = LinearLayout.VERTICAL
                addView(toastTitle, LinearLayout.LayoutParams(WRAP, WRAP).apply { bottomMargin = dp(2) })
                addView(toastText, LinearLayout.LayoutParams(WRAP, WRAP))
            },
            LinearLayout.LayoutParams(0, WRAP, 1f),
        )
        visibility = View.GONE
    }

    // Never touchable: it only tells, and what is under it stays usable. One width for every
    // message, so the card does not grow and shrink as the steps go by.
    private val toastParams = params(
        minOf(service.resources.displayMetrics.widthPixels - dp(24), dp(TOAST_MAX_DP)), WRAP, touchable = false,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = dp(TOAST_TOP_DP)
    }

    /** The request being worked on, for the toast's top line. Kept until the next one starts. */
    fun setTask(text: String) {
        task = text
    }

    /** The top line belongs to a request: while it runs and when it reports how it ended. */
    private fun title(): String? =
        task.takeIf { it.isNotBlank() && (phase == Phase.THINKING || phase == Phase.WORKING || phase == Phase.DONE || phase == Phase.ERROR) }
    private val hideToast = Runnable { toast.visibility = View.GONE }

    private fun say(text: String, glyph: Glyph, disc: Int, lingerMs: Long?) {
        handler.removeCallbacks(hideToast)
        if (text.isBlank()) {
            toast.visibility = View.GONE
            return
        }
        val top = title()
        toastTitle.text = top.orEmpty()
        toastTitle.visibility = if (top == null) View.GONE else View.VISIBLE
        toastText.text = text
        toastIcon.glyph = glyph
        toastIcon.disc = disc
        toast.visibility = if (inputView == null && !locked) View.VISIBLE else View.GONE
        if (lingerMs != null) handler.postDelayed(hideToast, lingerMs)
    }

    // ---- being out of the way ----

    private var homeY = barParams.y
    private var putAway = false
    private var locked = false

    /** The user closed the bar. It stays away until [putAway] is cleared by opening the app. */
    fun setPutAway(on: Boolean) {
        putAway = on
        applyShown()
    }

    /** Nothing of ours belongs on the lock screen. */
    fun setLocked(on: Boolean) {
        if (locked == on) return
        locked = on
        applyShown()
    }

    val shown: Boolean get() = !putAway && !locked

    private fun applyShown() {
        bar.visibility = if (shown) View.VISIBLE else View.GONE
        if (!shown) {
            handler.removeCallbacks(hideToast)
            toast.visibility = View.GONE
            hideInput()
        }
    }

    /**
     * Moves the bar so it covers none of [obstacles] (text fields and the keyboard, in screen
     * coordinates): somewhere to type is exactly where a bar must not sit. It goes back to where
     * the user left it as soon as that spot is clear again.
     */
    fun keepClearOf(obstacles: List<android.graphics.Rect>) {
        if (!bar.isAttachedToWindow || bar.height == 0 || bar.visibility != View.VISIBLE) return
        val at = IntArray(2).also { bar.getLocationOnScreen(it) }
        val h = bar.height
        val left = at[0]
        val right = left + bar.width
        val gap = dp(10)
        fun hits(top: Int) = obstacles.any { it.left < right && it.right > left && it.top < top + h + gap && it.bottom > top - gap }
        // A larger offset from the bottom is a smaller top, one for one.
        val homeTop = at[1] + (barParams.y - homeY)
        val top = if (!hits(homeTop)) homeTop else {
            val ceiling = dp(TOAST_TOP_DP + 90)
            // Just above the nearest thing in the way that leaves room, else up under the toast.
            obstacles.map { it.top - h - gap * 2 }.sortedDescending().firstOrNull { it > ceiling && !hits(it) } ?: ceiling
        }
        val y = barParams.y + (at[1] - top)
        if (y != barParams.y) {
            barParams.y = y
            wm.updateViewLayout(bar, barParams)
        }
    }

    // ---- state coming in ----

    fun show() {
        paintBar()
        wm.addView(bar, barParams)
        wm.addView(toast, toastParams)
    }

    fun remove() {
        handler.removeCallbacksAndMessages(null)
        runCatching { wm.removeView(bar) }
        runCatching { wm.removeView(toast) }
        if (cursorShown) runCatching { wm.removeView(cursor) }
        cursorShown = false
        hideInput()
    }

    /** The microphone's level, 0 to 1, for the Talk button's halo. */
    fun setMicLevel(level: Float) {
        for (slot in slots) if (slot.icon.live) slot.icon.level = level
    }

    fun setMic(on: Boolean) {
        micOn = on
        paintBar()
    }

    fun setPaused(on: Boolean) {
        paused = on
        paintBar()
        if (on) say("Paused. Resume when you are ready.", Glyph.PAUSE, GREY, null)
        else if (question == null) render(Status(phase, lastText))
    }

    /**
     * Says something once, over whatever the toast is showing: "Got it", "Next up". It stays
     * long enough to be read even if the agent reports its next step meanwhile, then the toast
     * goes back to the agent.
     */
    fun notice(text: String) {
        if (question != null) return
        noticeUntil = android.os.SystemClock.uptimeMillis() + NOTICE_MS
        say(text, Glyph.MIC, GREEN, null)
        handler.removeCallbacks(endNotice)
        handler.postDelayed(endNotice, NOTICE_MS)
    }

    private var noticeUntil = 0L
    private val endNotice = Runnable {
        noticeUntil = 0L
        if (paused) setPaused(true) else if (question == null) render(Status(phase, lastText))
    }

    fun render(status: Status) {
        phase = status.phase
        lastText = status.text
        paintBar()
        if (asking || android.os.SystemClock.uptimeMillis() < noticeUntil) return
        // A question waiting for an answer keeps the toast until it is answered.
        if (question != null || paused) return
        when (status.phase) {
            Phase.LISTENING -> say(status.text, Glyph.MIC, GREEN, 6000)
            // "Thinking" is announced with the request's own words; under a title that already
            // says them, the second line says what is going on instead.
            Phase.THINKING -> say(if (status.text == task) "Thinking…" else status.text, Glyph.DOTS, BLUE, null)
            Phase.WORKING -> say(status.text, Glyph.DOTS, BLUE, null)
            Phase.DONE -> say(if (status.text == task) "Done." else status.text, Glyph.ALLOW, GREEN, 7000)
            Phase.ERROR -> say(status.text, Glyph.CANCEL, RED, 9000)
            Phase.IDLE -> say(status.text, Glyph.MIC, GREY, 3000)
        }
        if (status.phase == Phase.DONE || status.phase == Phase.ERROR || status.phase == Phase.IDLE) hideCursor()
    }

    // ---- questions ----

    /**
     * Asks before a step that sends, pays, deletes or changes a setting: the question goes in
     * the toast, Cancel and Allow take over the bar. With [autoAllowSeconds] the question
     * answers itself with yes when the count reaches zero; Cancel still wins.
     */
    fun showConfirm(prompt: String, autoAllowSeconds: Int? = null, onAnswer: (Boolean) -> Unit) {
        hideConfirm()
        question = onAnswer
        allowLabel = "Allow"
        say(prompt, Glyph.PAUSE, AMBER, null)
        if (autoAllowSeconds != null) {
            var left = autoAllowSeconds
            val tick = object : Runnable {
                override fun run() {
                    if (question == null) return
                    if (left <= 0) {
                        answer(true)
                        return
                    }
                    allowLabel = "Allow ($left)"
                    paintBar()
                    left--
                    handler.postDelayed(this, 1000)
                }
            }
            countdown = tick
            tick.run()
        } else {
            paintBar()
        }
    }

    private fun answer(yes: Boolean) {
        val ask = question ?: return
        hideConfirm()
        ask(yes)
    }

    fun hideConfirm() {
        countdown?.let { handler.removeCallbacks(it) }
        countdown = null
        if (question == null) return
        question = null
        toast.visibility = View.GONE
        paintBar()
    }

    /**
     * The agent needs something from the user before it can go on. The question stays in the
     * toast until it is answered, and the bar offers Talk and Type to answer with.
     */
    fun showAsk(text: String) {
        asking = true
        handler.removeCallbacks(endNotice)
        noticeUntil = 0L
        // A question naming its choices runs longer than a status line, and has to be read whole.
        toastText.maxLines = 8
        say(text, Glyph.KEYBOARD, AMBER, null)
        paintBar()
    }

    fun hideAsk() {
        if (!asking) return
        asking = false
        toastText.maxLines = 4
        toast.visibility = View.GONE
        paintBar()
    }

    // ---- getting out of the agent's way ----

    /**
     * While on, touches go straight through the bar to the app underneath. The agent's own taps
     * are real touches on the glass: without this, one aimed at something under the bar would
     * press Stop instead.
     */
    fun passThrough(on: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (on) barParams.flags or flag else barParams.flags and flag.inv()
        if (flags == barParams.flags) return
        barParams.flags = flags
        if (bar.isAttachedToWindow) wm.updateViewLayout(bar, barParams)
    }

    /** Takes the bar and toast out of the picture for a screenshot the planner will read. */
    fun hideForCapture(on: Boolean) {
        val alpha = if (on) 0f else 1f
        bar.alpha = alpha
        toast.alpha = alpha
        cursor.alpha = alpha
    }

    // ---- cursor ----

    private val cursor = CursorView(service)

    // The whole display, true top-left to bottom-right, cutout and system bars included, so a
    // point here is the same point accessibility bounds and dispatched gestures talk about.
    private val cursorParams = run {
        val all = wm.maximumWindowMetrics.bounds
        params(all.width(), all.height(), touchable = false).apply {
            gravity = Gravity.TOP or Gravity.START
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }
    private var cursorShown = false

    /**
     * Sends the pointer to a screen point; [onArrive] runs when it gets there. It sets out from
     * the action bar the first time and from wherever it last was after that.
     */
    fun moveCursor(x: Int, y: Int, onArrive: () -> Unit = {}) {
        if (!cursorShown) {
            wm.addView(cursor, cursorParams)
            cursorShown = true
        }
        val at = IntArray(2).also { if (bar.isAttachedToWindow) bar.getLocationOnScreen(it) }
        cursor.glideTo(x.toFloat(), y.toFloat(), at[0] + bar.width / 2f, at[1].toFloat(), onArrive)
    }

    /** The request is over: the pointer fades and its window goes, so nothing of ours lingers. */
    fun hideCursor() {
        if (!cursorShown) return
        cursor.leave()
        handler.postDelayed({
            if (cursorShown && !cursor.placed) {
                runCatching { wm.removeView(cursor) }
                cursorShown = false
            }
        }, 320)
    }

    // ---- typed requests ----

    private var inputView: View? = null

    /**
     * Text mode: a one-line field that takes the keyboard, for when speaking is not an option.
     * It sits near the top so the keyboard never covers it, and is the one overlay window that
     * accepts focus. Send, the keyboard's own send key, back or a touch outside all close it.
     */
    fun showInput(onSend: (String) -> Unit) {
        hideInput()
        toast.visibility = View.GONE
        val imm = service.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        val field = android.widget.EditText(service).apply {
            hint = "Ask Automata to do something"
            setHintTextColor(0x99FFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            isSingleLine = true
            background = null
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        fun send() {
            val text = field.text.toString().trim()
            hideInput()
            if (text.isNotEmpty()) onSend(text)
        }
        field.setOnEditorActionListener { _, _, _ ->
            send()
            true
        }
        val view = object : LinearLayout(service) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                    if (event.action == android.view.KeyEvent.ACTION_UP) hideInput()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(8), dp(6))
            background = rounded(PANEL_TYPING, 28)
            addView(field, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(
                TextView(service).apply {
                    text = "Send"
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    background = rounded(BLUE, 20)
                    setOnClickListener { send() }
                },
            )
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) hideInput()
                false
            }
        }
        wm.addView(
            view,
            WindowManager.LayoutParams(
                service.resources.displayMetrics.widthPixels - dp(24),
                WRAP,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(TOAST_TOP_DP)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            },
        )
        inputView = view
        field.requestFocus()
        field.post { imm.showSoftInput(field, 0) }
    }

    fun hideInput() {
        inputView?.let { runCatching { wm.removeView(it) } }
        inputView = null
    }

    private fun params(w: Int, h: Int, touchable: Boolean) = WindowManager.LayoutParams(
        w,
        h,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT,
    )

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
        setStroke(dp(1), PANEL_EDGE)
    }

    private companion object {
        const val WRAP = WindowManager.LayoutParams.WRAP_CONTENT
        const val MAX_BUTTONS = 3
        const val NOTICE_MS = 3200L
        const val BAR_BOTTOM_DP = 84
        const val TOAST_TOP_DP = 56
        const val TOAST_MAX_DP = 380
        const val GREEN = 0xFF16A34A.toInt()
        const val RED = 0xFFDC2626.toInt()
        const val BLUE = 0xFF2563EB.toInt()
        const val AMBER = 0xFFD97706.toInt()
        const val GREY = 0xCC3B4050.toInt()

        // See-through, so the app underneath stays partly visible. No shadow with these: a
        // shadow is drawn under the view and would show through as a smudge.
        const val PANEL = 0xB31B1D24.toInt()          // bar and note: 70%
        const val PANEL_TYPING = 0xD91B1D24.toInt()   // text box: 85%, you are reading what you type
        const val PANEL_EDGE = 0x33FFFFFF
    }
}
