package com.automata.core

import android.util.Log

/**
 * The story of a run in plain lines, one event each, for a person (or another model) reading
 * logcat: what was heard, what each model answered, what was done.
 *
 *     adb logcat -s activitylog
 *
 *     Heard "change the wallpaper"
 *     haiku - request? {"kind":"request"}
 *     sonnet 4.1s - "change the wallpaper" | Clicking Wallpaper and style: ok
 *     Done "Wallpaper changed."
 *
 * The full prompts and replies stay under the "Automata" tag; this is the short version.
 */
object ActivityLog {
    const val TAG = "activitylog"

    fun line(text: String) {
        // One event, one line: a reply that spans lines would break the "one event each" reading.
        Log.i(TAG, text.replace(Regex("\\s*\\n\\s*"), " ").take(900))
    }

    fun heard(text: String) = line("Heard \"$text\"")

    /** A helper model's verdict on one question, such as "risky?" or "mid-task?". */
    fun verdict(model: String, question: String, answer: String?, seconds: Double) =
        line("$model ${"%.1f".format(seconds)}s - $question ${answer ?: "(no answer)"}")

    /** One planner turn: the request it is working on, then each thing it did and how that went. */
    fun turn(model: String, seconds: Double, task: String, steps: List<String>) =
        line("$model ${"%.1f".format(seconds)}s - \"$task\" | " + steps.joinToString(" | ").ifBlank { "(no command)" })
}
