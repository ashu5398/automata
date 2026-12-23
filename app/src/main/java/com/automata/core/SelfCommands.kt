package com.automata.core

/** Things the user can tell Automata to do to itself, as opposed to the phone. */
enum class Control { MIC_OFF, PAUSE, RESUME, STOP }

/**
 * Sentences that are about the assistant, said plainly enough to act on without asking a model.
 *
 * These must never reach the planner. It cannot see the action bar or the microphone state, so
 * "turn off the mic" would send it into the phone's settings looking for a microphone switch.
 * Anything less plain is caught by the helper model, which is given the same four meanings.
 */
object SelfCommands {
    private const val POLITE = "(?:hey |ok |okay |please |now |automata,? )*"
    private const val TAIL = "(?: please| now| for now| automata| to me| for a (?:bit|moment|second|minute))*"
    private const val MIC = "(?:the |your |my )?(?:mic|mike|microphone)"

    private val micOff = Regex(
        POLITE + "(?:" +
            "(?:you can |you may )?(?:stop|quit|end) (?:listening|hearing|the listening)|" +
            "(?:do not|don't|dont) listen(?: any ?more)?|" +
            "(?:turn|switch|shut) off $MIC|(?:turn|switch|shut) $MIC off|" +
            "(?:mute|disable|stop|close) $MIC|mute yourself|$MIC off|" +
            "go to sleep|that(?:'s| is) all|that will be all" +
            ")" + TAIL,
        RegexOption.IGNORE_CASE,
    )
    private val pause = Regex(POLITE + "(?:pause(?: it| that| the task)?|hold on|wait|one (?:second|moment|sec))" + TAIL, RegexOption.IGNORE_CASE)
    private val resume = Regex(POLITE + "(?:resume(?: it| the task)?|continue|carry on|go on|go ahead|keep going)" + TAIL, RegexOption.IGNORE_CASE)
    private val stop = Regex(
        POLITE + "(?:stop|cancel|abort|halt|never ?mind|forget it|leave it)(?: it| that| the task| task| everything)?" + TAIL,
        RegexOption.IGNORE_CASE,
    )

    /**
     * [busy]: a request is running. [paused]: it is being held. Pause, resume and stop only mean
     * something then; with nothing running, "wait" and "continue" are just words.
     */
    fun parse(utterance: String, busy: Boolean, paused: Boolean): Control? {
        val s = utterance.trim().trimEnd('.', '!', '?').trim()
        return when {
            micOff.matches(s) -> Control.MIC_OFF
            paused && resume.matches(s) -> Control.RESUME
            busy && stop.matches(s) -> Control.STOP
            busy && !paused && pause.matches(s) -> Control.PAUSE
            else -> null
        }
    }
}
