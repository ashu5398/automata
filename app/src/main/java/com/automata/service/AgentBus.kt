package com.automata.service

import com.automata.core.Phase
import kotlinx.coroutines.flow.MutableStateFlow

data class Status(val phase: Phase = Phase.IDLE, val text: String = "")

/** Process-wide state shared by the service, the overlay and the settings screen. */
object AgentBus {
    val status = MutableStateFlow(Status())
    val serviceConnected = MutableStateFlow(false)

    /** Hands-free listening is on: every sentence heard becomes a request. */
    val micOn = MutableStateFlow(false)

    /** The request now running, or the last one that ran. */
    val task = MutableStateFlow("")

    /** The running request is held between steps until the user resumes it. */
    val paused = MutableStateFlow(false)

    /** Requests waiting for the running one to finish, oldest first. */
    val queue = MutableStateFlow<List<String>>(emptyList())
    val log = MutableStateFlow<List<String>>(emptyList())

    fun post(phase: Phase, text: String) {
        status.value = Status(phase, text)
        android.util.Log.i("Automata", "== ${phase.name}: $text")
        log.value = (log.value + "${phase.name.lowercase()}: $text").takeLast(80)
    }
}
