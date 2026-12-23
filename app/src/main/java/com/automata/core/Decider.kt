package com.automata.core

import com.automata.llm.LlmClient
import com.automata.llm.Msg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** What a sentence heard during a running request is for. */
enum class MidTask { STOP, STEER, NEW, IGNORE, MIC_OFF, PAUSE, RESUME }

/** What a sentence heard with nothing running is: something to do, other talk, or "stop listening". */
enum class Heard { REQUEST, OTHER, MIC_OFF }

/**
 * The fast model for bounded questions with typed answers, so the planner only plans. Every
 * question has an offline answer for when no decision model is set or it does not reply in time;
 * for risk, "no clear answer" means ask the user rather than run.
 */
class Decider(private val llm: LlmClient?, private val model: String, private val plannerModel: String = "") {

    val enabled: Boolean get() = llm != null && model.isNotBlank()

    /** Decided once per request: does this need pixels, the element list, or both? */
    suspend fun perception(task: String, stats: TreeStats): Perception {
        val fallback = Heuristics.perception(task, stats)
        val json = ask(
            "screenshot?",
            """
            A phone agent is about to handle a request. It can read the screen as an element list
            (text labels, buttons, fields from the accessibility tree) and/or as a screenshot.
            Choose what it needs:
            - "tree": the request is about controls and text (navigate, tap, type, read a label).
            - "frame": a purely visual question with nothing to operate (what is in this photo?).
            - "both": it must operate the screen and also see pictures, colours, layout, a map,
              a game, or the element list below is too thin to describe the screen.
            Element list size: ${stats.total} nodes, ${stats.labeled} with text, ${stats.interactive} interactive, ${stats.webViews} web views.
            Request: ${task.take(500)}
            Reply with JSON only: {"perception":"tree"|"frame"|"both"}
            """.trimIndent(),
        ) ?: return fallback
        return when (json.optString("perception").lowercase()) {
            "tree" -> if (Heuristics.sparse(stats)) Perception.BOTH else Perception.TREE
            "frame" -> Perception.FRAME
            "both" -> Perception.BOTH
            else -> fallback
        }
    }

    /** true = confirm with the user, false = go ahead, null = no clear answer. */
    suspend fun risky(task: String, cmd: Command, target: Target?, element: String = ""): Boolean? {
        val json = ask(
            "risky?",
            """
            A phone agent is carrying out a request the user gave it, one touch at a time. Judge
            only the single touch below, not the request: the user already asked for the request,
            so a request that mentions deleting, sending or paying does not make its steps risky.

            risky = this touch by itself commits something that is hard to undo or reaches outside
            the phone: the final Send, Post, Pay, Buy, Book, Call, Delete, "Move to bin", Uninstall,
            Allow or Confirm button, or a switch for an account or security setting.

            not risky = everything that leads up to that and can be backed out of: opening an app,
            a page, a menu or a dialog, selecting or ticking items, a long press that starts
            selection, scrolling, searching, typing into a search box, taking a photo, playing
            media, moves in a game. An element with no label, or a generic one such as "Button",
            a picture or a checkbox, is not risky for that reason alone.

            User request: ${task.take(300)}
            Touch: ${cmd.describe()}
            Element: ${element.take(160).ifBlank { target?.label?.take(80) ?: "unknown" }}
            App: ${target?.packageName ?: "unknown"}
            Reply with JSON only: {"risky":true|false}
            """.trimIndent(),
        ) ?: return null
        return if (json.has("risky")) json.optBoolean("risky", true) else null
    }

    /**
     * With the microphone always on, not every sentence is meant for the phone. true = a request
     * to carry out, false = other talk, null = no clear answer (the caller decides).
     */
    suspend fun idle(heard: String, earlier: String = ""): Heard? {
        // What the assistant last said decides how a short reply reads: "the second one" is
        // idle talk on its own and an answer when the assistant has just asked which one.
        val context = if (earlier.isBlank()) "" else """

            Just before this, between the same speaker and the assistant:
            ${earlier.take(600)}
            If the sentence answers the assistant, gives it what it asked for, corrects it, or
            continues that request ("yes", "the second one", "no, the other app", a name, a
            number), it is a request, however short.
        """.trimIndent().prependIndent("            ")
        val json = ask(
            "request?",
            """
            A phone assistant's microphone is always on. It heard the sentence below. Is the
            speaker telling the assistant to do something on the phone, or asking it something
            about the phone or its screen?

            request = an instruction or question for the assistant: open or close an app, tap,
            scroll, go back, search, play, take a photo, send or call someone, change a setting,
            find or delete something, read or describe the screen. Short commands count.

            not a request = anything else: talking to another person, a remark or thinking
            aloud, a TV or video in the room, a greeting, a fragment that names no action.
$context
            Sentence: ${heard.take(300)}

            One special case, which is neither: mic_off = the speaker wants the assistant itself
            to stop listening ("stop listening", "turn off the mic", "you can stop now", "that's
            all, go to sleep"). That is about the assistant, not a setting on the phone.

            Reply with JSON only: {"kind":"request"|"other"|"mic_off"}
            """.trimIndent(),
            model.ifBlank { plannerModel },
        ) ?: return null
        return when (json.optString("kind").lowercase()) {
            "request" -> Heard.REQUEST
            "other" -> Heard.OTHER
            "mic_off" -> Heard.MIC_OFF
            else -> null
        }
    }

    /**
     * A sentence heard while a request is being carried out. It may be about that request, a
     * new one, or not for the assistant at all. null = no clear answer.
     */
    suspend fun midTask(heard: String, task: String, doing: String): MidTask? {
        val json = ask(
            "mid-task?",
            """
            A phone assistant is in the middle of carrying out a request. Its microphone, which
            is always on, heard a new sentence. Decide what the speaker wants.

            stop = give the whole request up; the speaker no longer wants it done at all: "stop",
            "cancel", "forget it", "never mind", "wait, don't do it", "leave it".
            steer = still wants the request done, but differently. More detail, a correction, a
            choice, or turning down what the assistant just picked or did: "not this one", "no,
            not that", "the other one", "use the blue one", "not that album", "the second one",
            "go back", "also set it for the lock screen", "make it smaller". Saying no to one
            choice is steer, not stop: the request goes on with another choice. An answer to a
            question the assistant has just asked is steer too, however short ("the fifth
            one", "both", "yes", a name).
            new = a different thing to do afterwards, not part of the request under way:
            "then call mom", "open maps", "what's the weather".
            ignore = not meant for the assistant: talking to someone else, a remark, a TV.

            Three more, about the assistant itself and not the phone:
            mic_off = stop listening to me: "stop listening", "turn off the mic", "mute yourself".
            The request under way carries on; only the microphone goes off.
            pause = hold the request for a moment without giving it up: "pause", "hold on a
            second", "wait, let me check something".
            resume = carry on with a request that is paused: "continue", "go on", "resume".

            Request under way: ${task.take(300)}
            What the assistant is doing right now: ${doing.take(200).ifBlank { "working" }}
            Sentence: ${heard.take(300)}
            Reply with JSON only: {"kind":"stop"|"steer"|"new"|"ignore"|"mic_off"|"pause"|"resume"}
            """.trimIndent(),
            model.ifBlank { plannerModel },
        ) ?: return null
        return when (json.optString("kind").lowercase()) {
            "stop" -> MidTask.STOP
            "steer" -> MidTask.STEER
            "new" -> MidTask.NEW
            "ignore" -> MidTask.IGNORE
            "mic_off" -> MidTask.MIC_OFF
            "pause" -> MidTask.PAUSE
            "resume" -> MidTask.RESUME
            else -> null
        }
    }

    /** Checks the planner's claim that it finished. null = no opinion, accept the claim. */
    suspend fun done(task: String, summary: String, screen: String): DoneCheck? {
        val json = ask(
            "done?",
            """
            A phone agent says it finished a request. Judge from the screen whether that is believable.
            If the request was a question, an answer in the agent's summary counts as finished.
            Request: ${task.take(300)}
            Agent's summary: ${summary.take(300)}
            Screen now:
            ${screen.take(3000)}
            Reply with JSON only: {"done":true|false,"why":"<short reason>"}
            """.trimIndent(),
        ) ?: return null
        if (!json.has("done")) return null
        return DoneCheck(json.optBoolean("done", true), json.optString("why"))
    }

    /**
     * Asked when the planner is going in circles: is the request in fact already done? Small
     * planners reach the right screen and then keep tapping instead of saying so. Uses the planner
     * model when no decision model is set, since this is what ends the loop. null = no opinion.
     */
    suspend fun fulfilled(task: String, screen: String): DoneCheck? {
        val json = ask(
            "already done?",
            """
            A phone agent is working on a request. Judge only from the screen: is the request already fulfilled, with nothing left to tap?
            A request to open or show something is fulfilled when that thing is what the screen is showing.
            Request: ${task.take(300)}
            Screen now:
            ${screen.take(3000)}
            Reply with JSON only: {"done":true|false,"why":"<short reason>"}
            """.trimIndent(),
            model.ifBlank { plannerModel },
        ) ?: return null
        if (!json.has("done")) return null
        return DoneCheck(json.optBoolean("done", false), json.optString("why"))
    }

    data class DoneCheck(val done: Boolean, val why: String)

    /** [what] names the question in a word or two, for the activity log. */
    private suspend fun ask(what: String, prompt: String, model: String = this.model): JSONObject? {
        val client = llm ?: return null
        if (model.isBlank()) return null
        val started = System.nanoTime()
        fun seconds() = (System.nanoTime() - started) / 1e9
        return try {
            val reply = withTimeout(8_000) { client.complete(model, listOf(Msg("user", prompt))) }
            // Models wrap JSON in prose or code fences; take the outermost object.
            val start = reply.indexOf('{')
            val end = reply.lastIndexOf('}')
            val json = if (start < 0 || end <= start) null else JSONObject(reply.substring(start, end + 1))
            ActivityLog.verdict(model, what, json?.toString() ?: reply.trim().take(120).ifBlank { null }, seconds())
            json
        } catch (e: CancellationException) {
            // A timeout is an answer ("no opinion"); a real cancellation must keep propagating.
            if (e is kotlinx.coroutines.TimeoutCancellationException) {
                ActivityLog.verdict(model, what, "(timed out)", seconds())
                null
            } else throw e
        } catch (e: Exception) {
            ActivityLog.verdict(model, what, "(failed: ${e.message?.take(80)})", seconds())
            null
        }
    }
}
