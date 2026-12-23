package com.automata.core

/**
 * Requests simple enough to run without a model call. Anything that does not match exactly goes
 * to the planner; a wrong instant match is worse than a slow correct answer.
 */
object InstantCommands {

    private val scroll = Regex("^(?:scroll|swipe|page) (up|down|left|right)$")
    private val open = Regex("^(?:open|launch|start) (?:the )?(.+?)(?: app)?$")
    private val type = Regex("^type (.+)$", RegexOption.IGNORE_CASE)

    /** [appExists] says whether a name resolves to an installed app, so "open the second email" falls through. */
    fun parse(utterance: String, appExists: (String) -> Boolean): List<Command>? {
        val original = utterance.trim().trimEnd('.', '!', '?')
        val s = original.lowercase().removePrefix("please ").trim()

        scroll.matchEntire(s)?.let { m ->
            return listOf(Command.Scroll(null, Direction.valueOf(m.groupValues[1].uppercase())))
        }
        when (s) {
            "back", "go back" -> return listOf(Command.Press(Key.BACK))
            "home", "go home", "go to home screen" -> return listOf(Command.Press(Key.HOME))
            "recents", "recent apps", "show recent apps", "app switcher" -> return listOf(Command.Press(Key.RECENTS))
            "notifications", "show notifications", "open notifications" ->
                return listOf(Command.Press(Key.NOTIFICATIONS))
            "press enter", "enter" -> return listOf(Command.Press(Key.ENTER))
        }
        // Keep the user's own casing for typed text.
        type.matchEntire(original)?.let { m -> return listOf(Command.Type(null, m.groupValues[1])) }
        open.matchEntire(s)?.let { m ->
            val name = m.groupValues[1]
            if (appExists(name)) return listOf(Command.Open(name))
        }
        return null
    }
}
