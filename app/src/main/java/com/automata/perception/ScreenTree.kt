package com.automata.perception

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.automata.core.Snapshot
import com.automata.core.TreeStats

class UiNode(
    val id: Int,
    val role: String,
    val label: String,
    val value: String,
    val flags: List<String>,
    val bounds: Rect,
    val isPassword: Boolean,
    val packageName: String,
    val info: AccessibilityNodeInfo,
)

class ScreenSnapshot(
    val nodes: List<UiNode>,
    val packageName: String,
    val screenW: Int,
    val screenH: Int,
    override val text: String,
    override val stats: TreeStats,
) : Snapshot {
    fun node(id: Int): UiNode? = nodes.firstOrNull { it.id == id }

    /** The smallest listed element containing a screen point, which is what a tap there would hit. */
    fun nodeAt(x: Int, y: Int): UiNode? =
        nodes.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.width().toLong() * it.bounds.height() }
}

/**
 * Flattens the accessibility tree into a short numbered list. Only elements that say something or
 * can be operated are kept: a raw tree is mostly layout containers, and every one costs tokens.
 */
object ScreenTree {
    private const val MAX_NODES = 160
    private const val MAX_TEXT = 80

    fun capture(service: AccessibilityService): ScreenSnapshot {
        val bounds = service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val b = Builder(bounds.width(), bounds.height())
        val roots = roots(service)
        for (root in roots) b.visit(root, absorbed = false, parentLabel = "")
        val pkg = service.rootInActiveWindow?.packageName?.toString()
            ?: roots.firstOrNull()?.packageName?.toString().orEmpty()
        val text = buildString {
            append("App: ").append(pkg.ifEmpty { "unknown" }).append('\n')
            if (b.nodes.isEmpty()) append("(no readable elements)\n")
            for (n in b.nodes) append(format(n, b.w, b.h)).append('\n')
            if (b.truncated) append("(list cut at $MAX_NODES elements; scroll to see more)\n")
        }
        return ScreenSnapshot(b.nodes, pkg, b.w, b.h, text, TreeStats(b.total, b.labeled, b.interactive, b.webViews, span(b.nodes, b.h)))
    }

    /** How much of the screen's height the labeled elements reach across, 0..1000. */
    private fun span(nodes: List<UiNode>, h: Int): Int {
        val labeled = nodes.filter { it.label.isNotEmpty() }
        if (labeled.isEmpty() || h <= 0) return 0
        return ((labeled.maxOf { it.bounds.bottom } - labeled.minOf { it.bounds.top }) * 1000L / h).toInt().coerceIn(0, 1000)
    }

    /** App windows, plus a system window only while it has focus (a dialog, the notification shade). */
    private fun roots(service: AccessibilityService): List<AccessibilityNodeInfo> {
        val fromWindows = runCatching {
            service.windows
                .filter {
                    it.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                        (it.type == AccessibilityWindowInfo.TYPE_SYSTEM && (it.isActive || it.isFocused))
                }
                .sortedByDescending { it.layer }
                .mapNotNull { it.root }
        }.getOrDefault(emptyList())
        return fromWindows.ifEmpty { listOfNotNull(service.rootInActiveWindow) }
    }

    private fun format(n: UiNode, w: Int, h: Int): String = buildString {
        append('[').append(n.id).append("] ").append(n.role)
        if (n.label.isNotEmpty()) append(" \"").append(n.label).append('"')
        if (n.value.isNotEmpty()) append(" value=\"").append(n.value).append('"')
        if (n.flags.isNotEmpty()) append(" (").append(n.flags.joinToString(", ")).append(')')
        // Centre in the same 0-1000 space as tap, so list entries can be matched to the screenshot.
        append(" @").append(n.bounds.centerX() * 1000 / w.coerceAtLeast(1))
        append(',').append(n.bounds.centerY() * 1000 / h.coerceAtLeast(1))
    }

    private class Builder(val w: Int, val h: Int) {
        val nodes = ArrayList<UiNode>()
        var total = 0
        var labeled = 0
        var interactive = 0
        var webViews = 0
        var truncated = false

        fun visit(node: AccessibilityNodeInfo, absorbed: Boolean, parentLabel: String) {
            if (!node.isVisibleToUser) return
            total++
            val cls = node.className?.toString().orEmpty()
            if (cls.contains("WebView")) webViews++

            val operable = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isScrollable || node.isCheckable
            var label = clean(ownLabel(node))
            // A clickable row usually has no text of its own; its meaning lives in child TextViews.
            // Fold those into the row so the planner sees one target instead of a button and loose text.
            var absorbing = false
            if (operable && label.isEmpty() && !node.isScrollable) {
                label = clean(descendantText(node, StringBuilder(), depth = 0).toString())
                absorbing = label.isNotEmpty()
            }

            // Plain text that only repeats its clickable parent's label (an icon's caption) adds nothing.
            val echo = !operable && label.isNotEmpty() && parentLabel.contains(label, ignoreCase = true)
            val listed = operable || (label.isNotEmpty() && !absorbed && !echo)
            if (listed) {
                if (label.isNotEmpty()) labeled++
                if (operable) interactive++
                if (nodes.size < MAX_NODES) {
                    val rect = Rect().also { node.getBoundsInScreen(it) }
                    val value = if (node.isEditable && !node.isPassword) clean(node.text?.toString().orEmpty()) else ""
                    nodes += UiNode(
                        id = nodes.size + 1,
                        role = if (node.isPassword) "PasswordField" else cls.substringAfterLast('.').ifEmpty { "View" },
                        // For a field the label is what it is for; what it holds goes in value.
                        label = if (node.isEditable) clean(fieldName(node)) else label,
                        value = value,
                        flags = flags(node),
                        bounds = rect,
                        isPassword = node.isPassword,
                        packageName = node.packageName?.toString().orEmpty(),
                        info = node,
                    )
                } else {
                    truncated = true
                }
            }
            val childAbsorbed = if (operable) absorbing else absorbed
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, childAbsorbed, if (operable) label else parentLabel)
            }
        }

        private fun ownLabel(node: AccessibilityNodeInfo): String = when {
            node.isPassword -> node.contentDescription?.toString() ?: node.hintText?.toString().orEmpty()
            else -> node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: node.hintText?.toString().orEmpty()
        }

        private fun fieldName(node: AccessibilityNodeInfo): String =
            node.hintText?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: node.viewIdResourceName?.substringAfterLast('/').orEmpty()

        private fun descendantText(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int): StringBuilder {
            if (depth > 4 || sb.length > MAX_TEXT) return sb
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                if (!c.isVisibleToUser || c.isClickable || c.isEditable || c.isPassword) continue
                val t = c.text?.toString()?.takeIf { it.isNotBlank() } ?: c.contentDescription?.toString()
                if (!t.isNullOrBlank()) {
                    if (sb.isNotEmpty()) sb.append(" · ")
                    sb.append(t)
                }
                descendantText(c, sb, depth + 1)
            }
            return sb
        }

        private fun insideClickable(node: AccessibilityNodeInfo): Boolean {
            var cur = node.parent
            repeat(4) {
                val n = cur ?: return false
                if (n.isClickable) return true
                cur = n.parent
            }
            return false
        }

        private fun flags(node: AccessibilityNodeInfo): List<String> = buildList {
            if (node.isClickable) add("clickable")
            // Said outright: a small model does not infer "cannot be clicked" from a missing flag.
            else if (!node.isEditable && !node.isScrollable && !node.isCheckable && !insideClickable(node)) add("text only")
            if (node.isEditable) add("editable")
            if (node.isScrollable) {
                // A list only offers a scroll action in a direction that still has content, so
                // this tells the planner that what it wants may be off screen, and which way.
                val ids = node.actionList.map { it.id }
                val back = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in ids
                val fwd = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in ids
                add(
                    when {
                        back && fwd -> "can scroll up and down"
                        back -> "can scroll up"
                        fwd -> "can scroll down"
                        else -> "scrollable"
                    },
                )
            }
            if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
            if (node.isSelected) add("selected")
            if (node.isFocused) add("focused")
            if (!node.isEnabled) add("disabled")
        }

        private fun clean(s: String): String =
            s.replace('\n', ' ').replace('"', '\'').trim().let { if (it.length > MAX_TEXT) it.take(MAX_TEXT) + "…" else it }
    }
}
