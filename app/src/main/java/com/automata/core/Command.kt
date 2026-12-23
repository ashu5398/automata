package com.automata.core

enum class Direction { UP, DOWN, LEFT, RIGHT }

enum class Key { BACK, HOME, RECENTS, NOTIFICATIONS, ENTER }

/**
 * One line of planner output. Coordinates in [Tap] and [Swipe] are normalized to 0..1000 on both
 * axes so they do not depend on the size the screenshot was downscaled to.
 */
sealed interface Command {
    data class Click(val id: Int) : Command
    data class LongClick(val id: Int) : Command
    data class Tap(val x: Int, val y: Int) : Command
    data class Type(val id: Int?, val text: String) : Command
    data class Scroll(val id: Int?, val dir: Direction) : Command
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : Command
    data class Press(val key: Key) : Command
    data class Open(val app: String) : Command
    data class Wait(val ms: Long) : Command
    data object Look : Command

    /** The opposite of [Look]: back to the element list alone. */
    data object ListOnly : Command

    /** What the planner says it is looking for, and the element it found for it ([id] null = none). */
    data class Plan(val want: String, val id: Int?) : Command
    data class Say(val text: String) : Command

    /**
     * Something the planner read and will need on a later screen. It only ever sees the current
     * screen, so a fact it does not write down is gone as soon as it leaves.
     */
    data class Note(val text: String) : Command

    /** A question for the user. The request waits for the answer and then carries on. */
    data class Ask(val text: String) : Command
    data class Done(val summary: String) : Command
    data class Fail(val reason: String) : Command

    /** True when running the command changes something on the device. */
    val acts: Boolean
        get() = when (this) {
            is Look, is ListOnly, is Say, is Note, is Ask, is Done, is Fail, is Wait, is Plan -> false
            else -> true
        }

    fun describe(): String = when (this) {
        is Click -> "click $id"
        is LongClick -> "long_click $id"
        is Tap -> "tap $x $y"
        is Type -> if (id != null) "type $id \"$text\"" else "type \"$text\""
        is Scroll -> "scroll ${id ?: "-"} ${dir.name.lowercase()}"
        is Swipe -> "swipe $x1 $y1 $x2 $y2"
        is Press -> "press ${key.name.lowercase()}"
        is Open -> "open \"$app\""
        is Wait -> "wait $ms"
        is Look -> "look"
        is ListOnly -> "list"
        is Plan -> "plan \"$want | ${id ?: "NONE"}\""
        is Say -> "say \"$text\""
        is Note -> "note \"$text\""
        is Ask -> "ask \"$text\""
        is Done -> "done \"$summary\""
        is Fail -> "fail \"$reason\""
    }
}

/**
 * The same command in words for the person watching: "Clicking Submit", not "click 13". The
 * element's own text names it; its number is only for an element that has none. [label] is
 * whatever the screen calls the thing the command lands on.
 */
fun Command.narrate(label: String? = null): String {
    val name = label.orEmpty().replace(Regex("\\s+"), " ").trim()
        // A bare role says no more than the number would.
        .takeUnless { it.isEmpty() || it.lowercase() in NAMELESS }
        ?.let { if (it.length > 40) it.take(39).trimEnd() + "…" else it }
    return when (this) {
        is Command.Click -> "Clicking ${name ?: "item $id"}"
        is Command.LongClick -> "Pressing and holding ${name ?: "item $id"}"
        is Command.Tap -> if (name != null) "Tapping $name" else "Tapping the screen"
        is Command.Type -> "Typing \"${text.take(40)}\"" + if (name != null) " into $name" else ""
        is Command.Scroll -> "Scrolling ${dir.name.lowercase()}"
        is Command.Swipe -> "Swiping"
        is Command.Press -> when (key) {
            Key.BACK -> "Going back"
            Key.HOME -> "Going to the home screen"
            Key.RECENTS -> "Opening recent apps"
            Key.NOTIFICATIONS -> "Opening notifications"
            Key.ENTER -> "Pressing enter"
        }
        is Command.Open -> "Opening $app"
        is Command.Wait -> "Waiting a moment"
        is Command.Look -> "Looking at the screen"
        is Command.ListOnly -> "Reading the screen"
        is Command.Plan -> "Thinking"
        is Command.Say -> text
        is Command.Note -> "Noting: $text"
        is Command.Ask -> text
        is Command.Done -> summary
        is Command.Fail -> reason
    }
}

private val NAMELESS = setOf("button", "image", "icon", "view", "item", "enter")

object CommandParser {

    /** Parses one line. Returns null for anything that is not a command (model chatter, blanks). */
    fun parse(raw: String): Command? {
        // Bullet first, then code fence: models write "- `click 3`".
        val line = raw.trim().trimStart('-', '*', '>', ' ').trim('`', ' ')
        if (line.isEmpty()) return null
        val tokens = tokenize(line)
        if (tokens.isEmpty()) return null
        val verb = tokens[0].text.lowercase()
        val args = tokens.drop(1)
        return when (verb) {
            "click" -> args.intAt(0)?.let { Command.Click(it) }
            "long_click", "longclick" -> args.intAt(0)?.let { Command.LongClick(it) }
            "tap" -> {
                val x = args.coordAt(0)
                val y = args.coordAt(1)
                if (x != null && y != null) Command.Tap(x, y) else null
            }
            "type" -> when {
                args.size >= 2 && args.intAt(0) != null ->
                    Command.Type(args.intAt(0), args.drop(1).joinToString(" ") { it.text })
                args.isNotEmpty() -> Command.Type(null, args.joinToString(" ") { it.text })
                else -> null
            }
            "scroll" -> when (args.size) {
                1 -> direction(args[0].text)?.let { Command.Scroll(null, it) }
                2 -> direction(args[1].text)?.let { Command.Scroll(args.intAt(0), it) }
                else -> null
            }
            "swipe" -> {
                val c = (0..3).map { args.coordAt(it) }
                if (c.all { it != null }) Command.Swipe(c[0]!!, c[1]!!, c[2]!!, c[3]!!) else null
            }
            "press" -> args.getOrNull(0)?.let { key(it.text) }?.let { Command.Press(it) }
            "open" -> args.joinToString(" ") { it.text }.takeIf { it.isNotBlank() }?.let { Command.Open(it) }
            "wait" -> args.getOrNull(0)?.text?.toLongOrNull()?.let { Command.Wait(it.coerceIn(0, 5000)) }
            "look" -> if (args.isEmpty()) Command.Look else null
            "list" -> if (args.isEmpty()) Command.ListOnly else null
            "plan" -> {
                val text = args.joinToString(" ") { it.text }
                val found = text.substringAfterLast('|', "").trim().trim('[', ']', '#', '.').toIntOrNull()
                Command.Plan(text.substringBeforeLast('|').trim(), found)
            }
            "say" -> args.joinToString(" ") { it.text }.takeIf { it.isNotBlank() }?.let { Command.Say(it) }
            "note" -> args.joinToString(" ") { it.text }.takeIf { it.isNotBlank() }?.let { Command.Note(it) }
            "ask" -> args.joinToString(" ") { it.text }.takeIf { it.isNotBlank() }?.let { Command.Ask(it) }
            "done" -> Command.Done(args.joinToString(" ") { it.text })
            "fail" -> Command.Fail(args.joinToString(" ") { it.text })
            else -> null
        }
    }

    private data class Token(val text: String, val quoted: Boolean)

    // Small models copy the list notation and write "click [3]" or "click #3".
    private fun List<Token>.intAt(i: Int): Int? =
        getOrNull(i)?.takeIf { !it.quoted }?.text?.trim('[', ']', '#', ',', '.')?.toIntOrNull()

    private fun List<Token>.coordAt(i: Int): Int? = intAt(i)?.takeIf { it in 0..1000 }

    private fun direction(s: String): Direction? =
        Direction.entries.firstOrNull { it.name.equals(s, ignoreCase = true) }

    private fun key(s: String): Key? = when (s.lowercase()) {
        "back" -> Key.BACK
        "home" -> Key.HOME
        "recents", "recent" -> Key.RECENTS
        "notifications" -> Key.NOTIFICATIONS
        "enter", "return", "search", "go" -> Key.ENTER
        else -> null
    }

    /** Splits on whitespace, keeping "double quoted" spans (with \" and \\ escapes) as one token. */
    private fun tokenize(line: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c.isWhitespace() -> i++
                c == '"' -> {
                    val sb = StringBuilder()
                    i++
                    while (i < line.length && line[i] != '"') {
                        if (line[i] == '\\' && i + 1 < line.length) {
                            i++
                            sb.append(if (line[i] == 'n') '\n' else line[i])
                        } else {
                            sb.append(line[i])
                        }
                        i++
                    }
                    i++ // closing quote, or end of line when the model forgot it
                    out += Token(sb.toString(), quoted = true)
                }
                else -> {
                    val start = i
                    while (i < line.length && !line[i].isWhitespace()) i++
                    out += Token(line.substring(start, i), quoted = false)
                }
            }
        }
        return out
    }
}

/** Turns a stream of text deltas into complete lines, so each command can run as soon as it ends. */
class LineSplitter {
    private val buf = StringBuilder()

    fun feed(delta: String): List<String> {
        buf.append(delta)
        val lines = ArrayList<String>()
        while (true) {
            val nl = buf.indexOf("\n")
            if (nl < 0) break
            lines += buf.substring(0, nl)
            buf.delete(0, nl + 1)
        }
        return lines
    }

    fun flush(): String? = buf.toString().takeIf { it.isNotBlank() }.also { buf.setLength(0) }
}
