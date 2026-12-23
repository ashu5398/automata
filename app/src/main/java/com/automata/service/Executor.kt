package com.automata.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Point
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.automata.core.Command
import com.automata.core.Direction
import com.automata.core.ExecResult
import com.automata.core.Key
import com.automata.core.Target
import com.automata.perception.AppResolver
import com.automata.perception.ScreenSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Runs commands. Node actions come first: they hit the element itself, whatever is drawn over it
 * and wherever it has moved to. A synthetic touch at coordinates is the fallback, for elements
 * that refuse the action and for targets the tree does not contain.
 */
class Executor(
    private val service: AccessibilityService,
    private val apps: AppResolver,
    /** True when our own overlay sits over this point and would swallow a touch there. */
    private val covered: (x: Int, y: Int) -> Boolean = { _, _ -> false },
) {

    fun target(cmd: Command, snap: ScreenSnapshot): Target? = when (cmd) {
        is Command.Click -> snap.node(cmd.id)?.toTarget()
        is Command.LongClick -> snap.node(cmd.id)?.toTarget()
        is Command.Type ->
            if (cmd.id != null) snap.node(cmd.id)?.toTarget()
            else focused()?.let { Target(it.hintText?.toString().orEmpty(), it.packageName?.toString().orEmpty(), it.isPassword) }
        is Command.Tap -> {
            val p = toScreen(cmd.x, cmd.y, snap)
            snap.nodeAt(p.x, p.y)?.toTarget() ?: Target("", snap.packageName)
        }
        is Command.Scroll -> cmd.id?.let { snap.node(it)?.toTarget() } ?: Target("", snap.packageName)
        is Command.Swipe -> Target("", snap.packageName)
        is Command.Press ->
            // Enter lands in the focused app. Back, home and the rest are system keys with no target.
            if (cmd.key == Key.ENTER) Target("enter", focused()?.packageName?.toString() ?: snap.packageName) else null
        else -> null
    }

    /** Where on screen a command lands, for the companion cursor. */
    fun point(cmd: Command, snap: ScreenSnapshot): Point? = when (cmd) {
        is Command.Click -> snap.node(cmd.id)?.let { Point(it.bounds.centerX(), it.bounds.centerY()) }
        is Command.LongClick -> snap.node(cmd.id)?.let { Point(it.bounds.centerX(), it.bounds.centerY()) }
        is Command.Type -> cmd.id?.let { snap.node(it) }?.let { Point(it.bounds.centerX(), it.bounds.centerY()) }
        is Command.Scroll -> cmd.id?.let { snap.node(it) }?.let { Point(it.bounds.centerX(), it.bounds.centerY()) }
        is Command.Tap -> toScreen(cmd.x, cmd.y, snap)
        is Command.Swipe -> toScreen(cmd.x1, cmd.y1, snap)
        else -> null
    }

    suspend fun execute(cmd: Command, snap: ScreenSnapshot): ExecResult = when (cmd) {
        is Command.Click -> click(cmd.id, snap, long = false)
        is Command.LongClick -> click(cmd.id, snap, long = true)
        is Command.Tap -> toScreen(cmd.x, cmd.y, snap).let { result(tap(it.x, it.y, 60), "gesture was cancelled") }
        is Command.Type -> type(cmd, snap)
        is Command.Scroll -> scroll(cmd, snap)
        is Command.Swipe -> {
            val a = toScreen(cmd.x1, cmd.y1, snap)
            val b = toScreen(cmd.x2, cmd.y2, snap)
            result(swipe(a.x, a.y, b.x, b.y), "gesture was cancelled")
        }
        is Command.Press -> press(cmd.key)
        is Command.Open -> result(
            apps.launch(cmd.app),
            "no installed app is called \"${cmd.app}\"" + apps.closest(cmd.app).takeIf { it.isNotEmpty() }
                ?.let { ". The request was spoken and may have been misheard; installed apps with similar names: ${it.joinToString()}" }
                .orEmpty(),
        )
        is Command.Wait -> {
            delay(cmd.ms)
            ExecResult(true)
        }
        else -> ExecResult(true)
    }

    private suspend fun click(id: Int, snap: ScreenSnapshot, long: Boolean): ExecResult {
        val node = snap.node(id) ?: return ExecResult(false, "no element $id on this screen")
        // refresh() re-reads the node from the app; false means the view is gone.
        if (!node.info.refresh()) return ExecResult(false, "element $id is no longer on screen")
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        // The listed element may be a label inside the real button: walk up to the clickable ancestor.
        val x = node.bounds.centerX()
        val y = node.bounds.centerY()
        // Web pages receive an accessibility click as a bare "click" event with no touch behind
        // it. Pages that listen for pointer or touch events (games, custom widgets) accept it,
        // report success and do nothing. A real touch is what they are built for.
        if (inWebView(node.info) && node.info.isVisibleToUser && !covered(x, y)) {
            return result(tap(x, y, if (long) 650 else 60), "element $id did not respond")
        }
        var cur: AccessibilityNodeInfo? = node.info
        var clickable = false
        repeat(5) {
            val n = cur ?: return@repeat
            val can = if (long) n.isLongClickable else n.isClickable
            if (can) clickable = true
            if (can && n.isEnabled && n.performAction(action)) return ExecResult(true)
            cur = n.parent
        }
        // Tapping plain text "succeeds" and changes nothing, and the planner then taps it forever.
        if (!clickable && !long) {
            return ExecResult(false, "element $id is plain text, not a button. If the screen already shows what the task asks for, finish with done")
        }
        return result(tap(x, y, if (long) 650 else 60), "element $id did not respond")
    }

    private fun inWebView(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        repeat(40) {
            val n = cur ?: return false
            if (n.className?.contains("WebView") == true) return true
            cur = n.parent
        }
        return false
    }

    private suspend fun type(cmd: Command.Type, snap: ScreenSnapshot): ExecResult {
        val field: AccessibilityNodeInfo = if (cmd.id != null) {
            val node = snap.node(cmd.id) ?: return ExecResult(false, "no element ${cmd.id} on this screen")
            if (!node.info.refresh()) return ExecResult(false, "element ${cmd.id} is no longer on screen")
            node.info
        } else {
            focused() ?: return ExecResult(false, "no text field has focus; click one first")
        }
        if (field.isPassword) return ExecResult(false, "password fields are the user's to fill in")
        // Never click as a side effect of typing: a planner that names the wrong element would
        // press whatever it named. It has to click on purpose, then type into what gets focus.
        if (!field.isEditable) return ExecResult(false, "that element is not a text field; click it, then use type without an id")
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cmd.text)
        }
        return result(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args), "the field refused the text")
    }

    // Screens often nest a list inside a full-size wrapper that scrolls nothing itself.
    private fun scrollables(snap: ScreenSnapshot) =
        snap.nodes.filter { it.info.isScrollable }.sortedByDescending { it.bounds.width().toLong() * it.bounds.height() }

    private suspend fun scroll(cmd: Command.Scroll, snap: ScreenSnapshot): ExecResult {
        // "Down" means show content further down, which is scrolling forward.
        val forward = cmd.dir == Direction.DOWN || cmd.dir == Direction.RIGHT
        val wanted = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val opposite = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        fun com.automata.perception.UiNode.can(action: Int) = info.actionList.any { it.id == action }

        val candidates = if (cmd.id != null) {
            val named = snap.node(cmd.id) ?: return ExecResult(false, "no element ${cmd.id} on this screen")
            // Given a row instead of its list, scroll the lists on screen rather than swipe the row.
            if (named.info.isScrollable) listOf(named) else scrollables(snap)
        } else {
            scrollables(snap)
        }
        candidates.forEach { it.info.refresh() }
        val node = candidates.firstOrNull { it.info.isScrollable && it.can(wanted) } ?: candidates.firstOrNull()
        if (node != null && node.info.isScrollable) {
            if (node.can(wanted) && node.info.performAction(wanted)) return ExecResult(true)
            // The list says it is at this end. A swipe would do nothing and report success,
            // and the planner would keep scrolling into the wall.
            if (!node.can(wanted) && candidates.any { it.can(opposite) }) {
                val other = when (cmd.dir) {
                    Direction.DOWN -> "up"
                    Direction.UP -> "down"
                    Direction.RIGHT -> "left"
                    Direction.LEFT -> "right"
                }
                return ExecResult(false, "nothing further ${cmd.dir.name.lowercase()}; this list can only scroll $other")
            }
        }
        // No scrollable node, or it is at its end by its own account: drag a finger the other way.
        val r = node?.bounds
        val cx = r?.centerX() ?: (snap.screenW / 2)
        val cy = r?.centerY() ?: (snap.screenH / 2)
        val dx = (r?.width() ?: snap.screenW) * 3 / 10
        val dy = (r?.height() ?: snap.screenH) * 3 / 10
        val ok = when (cmd.dir) {
            Direction.DOWN -> swipe(cx, cy + dy, cx, cy - dy)
            Direction.UP -> swipe(cx, cy - dy, cx, cy + dy)
            Direction.RIGHT -> swipe(cx + dx, cy, cx - dx, cy)
            Direction.LEFT -> swipe(cx - dx, cy, cx + dx, cy)
        }
        return result(ok, "could not scroll")
    }

    private fun press(key: Key): ExecResult = when (key) {
        Key.BACK -> global(AccessibilityService.GLOBAL_ACTION_BACK)
        Key.HOME -> global(AccessibilityService.GLOBAL_ACTION_HOME)
        Key.RECENTS -> global(AccessibilityService.GLOBAL_ACTION_RECENTS)
        Key.NOTIFICATIONS -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
        Key.ENTER -> {
            val field = focused()
            when {
                field == null -> ExecResult(false, "no text field has focus")
                // The keyboard's own action (Search, Go, Send), without needing the keyboard on screen.
                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) -> ExecResult(true)
                else -> ExecResult(false, "the field has no enter action; click its search or send button instead")
            }
        }
    }

    private fun global(action: Int) = result(service.performGlobalAction(action), "the system refused")

    private fun focused(): AccessibilityNodeInfo? = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    private fun toScreen(x: Int, y: Int, snap: ScreenSnapshot) = Point(x * snap.screenW / 1000, y * snap.screenH / 1000)

    private suspend fun tap(x: Int, y: Int, durationMs: Long): Boolean =
        gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs)

    private suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean =
        gesture(
            Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                lineTo(x2.toFloat(), y2.toFloat())
            },
            350,
        )

    private suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val description = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }

            override fun onCancelled(g: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }
        if (!service.dispatchGesture(description, callback, null) && cont.isActive) cont.resume(false)
    }

    private fun result(ok: Boolean, failure: String) = if (ok) ExecResult(true) else ExecResult(false, failure)

    private fun com.automata.perception.UiNode.toTarget() =
        Target(label.ifEmpty { value }, packageName, isPassword, toggles = info.isCheckable)
}
