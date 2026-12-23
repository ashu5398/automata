package com.automata.core

/** What the planner is shown each step. */
enum class Perception { TREE, FRAME, BOTH }

data class TreeStats(
    val total: Int,
    val labeled: Int,
    val interactive: Int,
    val webViews: Int = 0,
    /** Height of the band that holds every labeled element, 0..1000 of the screen. */
    val span: Int = 1000,
)

/** Offline stand-ins for the decision model. Used when none is configured, or when it fails. */
object Heuristics {

    private val visualWords = Regex(
        "\\b(see|look|looks|color|colour|image|photo|picture|pic|animal|visible|describe|draw|" +
            "drawing|chart|graph|map|video|icon|logo|face|wearing|shape|screenshot|what is this|what's this)\\b",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A tree that cannot carry the screen: almost nothing labeled, or a web/canvas surface that
     * exposes a single container. Games, maps, camera and many WebViews land here.
     */
    fun sparse(stats: TreeStats): Boolean =
        stats.labeled < 4 || stats.interactive < 2 || (stats.webViews > 0 && stats.labeled < 8) ||
            // A tab bar and nothing else: the app draws its content without describing it, so the
            // list looks complete while most of the screen is missing from it.
            stats.span < MIN_SPAN

    const val MIN_SPAN = 350

    fun perception(task: String, stats: TreeStats): Perception = when {
        visualWords.containsMatchIn(task) -> Perception.BOTH
        sparse(stats) -> Perception.BOTH
        else -> Perception.TREE
    }

    private val FILLER = setOf("the", "and", "for", "app", "open", "show", "find", "with", "page", "screen", "button", "icon")

    private val NAVIGATION = setOf("search", "back", "navigate", "more", "menu", "close", "cancel", "next", "tab", "home", "all")

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && it !in FILLER }

    /**
     * Whether an element's [label] has anything to do with what the planner is after. An unlabeled
     * element cannot be judged and passes. Word stems are compared by prefix: "apps" meets "app".
     */
    fun related(want: String, label: String): Boolean {
        val l = words(label)
        if (l.isEmpty()) return true
        // Ways of getting around are always fair, whatever the planner is looking for.
        if (l.any { it in NAVIGATION }) return true
        val w = words(want)
        return l.any { a -> w.any { b -> a.startsWith(b) || b.startsWith(a) } }
    }
}
