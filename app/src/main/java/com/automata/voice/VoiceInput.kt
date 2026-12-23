package com.automata.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Hands-free listening on the phone's own speech recognizer: no key, no audio upload by this app.
 *
 * Two ways of staying on, best first:
 *  - Held (Android 13+): [HeldMic] keeps the microphone open and gives the recognizer only the
 *    stretches where someone speaks. The microphone is never let go between sentences.
 *  - Loop: the recognizer opens the microphone itself, hears one utterance and stops; it is
 *    started again each time, so the microphone visibly drops and comes back. Used when the
 *    phone's recognizer will not take audio from the app, or the app cannot hold the microphone.
 *
 * All calls must come from the main thread, which SpeechRecognizer requires.
 */
class VoiceInput(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    /** Listening has ended for good: [stop] was called, or it cannot go on (the reason, if any). */
    private val onStopped: (String?) -> Unit,
    /** How loud the microphone hears it now, 0 to 1 over the room's noise. For a level meter. */
    private val onLevel: (Float) -> Unit = {},
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var mic: HeldMic? = null
    private var held = Build.VERSION.SDK_INT >= 33
    private var heldWorked = false
    private var heldStrikes = 0
    private var onDevice = true
    private var hardErrors = 0
    private var sessionStart = 0L
    private var lastPartial = ""

    /** True from [start] until [stop] or an error that ends the loop. */
    var listening = false
        private set

    private val again = Runnable { if (listening && !held) listenOnce(null) }

    fun start() {
        if (listening) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onStopped("Microphone is off. Open Automata to allow it.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStopped("This phone has no speech recognizer. Type the request instead.")
            return
        }
        listening = true
        hardErrors = 0
        if (held) startHeld() else listenOnce(null)
    }

    fun stop() {
        val was = listening
        shutDown()
        if (was) onStopped(null)
    }

    fun destroy() = shutDown()

    private fun shutDown() {
        listening = false
        onLevel(0f)
        handler.removeCallbacks(again)
        mic?.stop()
        mic = null
        release()
    }

    private fun release() {
        recognizer?.destroy()
        recognizer = null
    }

    private fun startHeld() {
        Log.d(TAG, "mic: holding the microphone")
        mic = HeldMic(
            onSpeech = { audio -> handler.post { if (listening && held) listenOnce(audio) else audio.close() } },
            onFailed = { why -> handler.post { dropToLoop(why) } },
            onLevel = { level -> handler.post { if (listening) onLevel(level) } },
        ).also { it.start() }
    }

    /** Held mode is not possible on this phone after all: carry on the plain way. */
    private fun dropToLoop(why: String) {
        if (!held) return
        Log.d(TAG, "mic: cannot hold the microphone ($why); using the recognizer's own")
        held = false
        mic?.stop()
        mic = null
        release()
        if (listening) handler.postDelayed(again, RESTART_MS)
    }

    private fun listenOnce(audio: ParcelFileDescriptor?) {
        // One recognizer for the whole time the mic is on.
        val r = recognizer ?: (
            if (onDevice && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            ).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if (audio != null && Build.VERSION.SDK_INT >= 33) {
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, HeldMic.RATE)
        }
        sessionStart = SystemClock.elapsedRealtime()
        lastPartial = ""
        r.startListening(intent)
        // The recognizer has its own copy of the descriptor by now; ours would keep the pipe open.
        if (audio != null) handler.postDelayed({ runCatching { audio.close() } }, 1500)
    }

    private fun sessionAge() = SystemClock.elapsedRealtime() - sessionStart

    private fun fail(message: String) {
        shutDown()
        onStopped(message)
    }

    private fun Bundle?.best(): String =
        this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private val listener = object : RecognitionListener {
        override fun onPartialResults(partialResults: Bundle?) {
            if (!listening) return
            partialResults.best().trim().takeIf { it.isNotBlank() }?.let {
                lastPartial = it
                onPartial(it)
            }
        }

        override fun onResults(results: Bundle?) {
            if (!listening) return
            hardErrors = 0
            // Fed from a pipe, this phone's recognizer ends with an empty final result: the words
            // it recognized are in the last partial one.
            val text = results.best().trim().ifBlank { lastPartial }
            lastPartial = ""
            Log.d(TAG, "mic: result after ${sessionAge()} ms (held=$held): ${text.take(60)}")
            if (held) {
                if (text.isNotBlank()) heldWorked = true
                mic?.sessionOver()
            } else {
                handler.postDelayed(again, RESTART_MS)
            }
            if (text.isNotBlank()) onFinal(text)
        }

        override fun onError(error: Int) {
            if (!listening) return
            Log.d(TAG, "mic: error $error after ${sessionAge()} ms (held=$held, onDevice=$onDevice)")
            val nothingHeard = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                fail("Microphone is off. Open Automata to allow it.")
                return
            }
            if (held) {
                // A cough or a door is "speech" to a loudness check and "nothing" to the
                // recognizer: normal. Anything else, before held mode has ever produced words,
                // means this recognizer will not take audio from the app.
                if (!nothingHeard && !heldWorked && ++heldStrikes >= 2) {
                    dropToLoop("recognizer error $error")
                    return
                }
                if (!nothingHeard) release()
                mic?.sessionOver()
                val text = lastPartial
                lastPartial = ""
                if (text.isNotBlank()) onFinal(text)
                return
            }
            when {
                // Nobody spoke. That is the normal case while waiting: listen again.
                nothingHeard -> {
                    hardErrors = 0
                    handler.postDelayed(again, RESTART_MS)
                }
                // The on-device recognizer may lack this language; the ordinary one may have it.
                onDevice && hardErrors == 0 -> {
                    onDevice = false
                    hardErrors++
                    release()
                    handler.postDelayed(again, RESTART_MS)
                }
                // Busy, client and server hiccups usually clear on a fresh recognizer. A fault
                // that keeps coming back must end the loop rather than spin.
                ++hardErrors > MAX_HARD_ERRORS -> fail(
                    if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                        "Speech recognition needs a connection on this phone."
                    } else "Speech recognition failed (code $error).",
                )
                else -> {
                    release()
                    handler.postDelayed(again, RETRY_MS)
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            // Only the recognizer's own microphone reports here; held mode has a better meter.
            if (listening && !held) onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private companion object {
        const val TAG = "Automata"
        const val RESTART_MS = 150L
        const val RETRY_MS = 1200L
        const val MAX_HARD_ERRORS = 4
    }
}
