package com.automata.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.sqrt

/**
 * Keeps the microphone open for as long as hands-free listening is on, and notices speech.
 *
 * Android's speech recognizer lets go of the microphone every time it decides a sentence (or a
 * silence) is over, which on screen is a microphone that keeps switching off and on. Here the app
 * holds the microphone itself and listens for loudness only. When someone starts speaking, the
 * last half second plus everything that follows is handed to the recognizer through a pipe, so the
 * recognizer never touches the microphone and nothing is said to it during silence.
 */
class HeldMic(
    /** Speech began: read the audio (16 kHz mono 16-bit) from this descriptor. Called off the main thread. */
    private val onSpeech: (ParcelFileDescriptor) -> Unit,
    /** The microphone could not be opened or delivers nothing. Called off the main thread. */
    private val onFailed: (String) -> Unit,
    /**
     * How loud it is right now against the room's own noise, 0 (the room) to 1 (clear speech),
     * about sixteen times a second. Called off the main thread.
     */
    private val onLevel: (Float) -> Unit = {},
) {
    private enum class State { IDLE, STREAMING, WAITING }

    @Volatile private var running = false
    @Volatile private var state = State.IDLE
    private var thread: Thread? = null
    private var queue: LinkedBlockingQueue<ByteArray>? = null

    @SuppressLint("MissingPermission") // The caller checks RECORD_AUDIO before starting.
    fun start() {
        if (running) return
        running = true
        thread = Thread({ run() }, "automata-mic").also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        running = false
        endStream()
        thread = null
    }

    /** The recognizer has finished with the last stretch of speech; the next one may start. */
    fun sessionOver() {
        endStream()
        state = State.IDLE
    }

    private fun endStream() {
        queue?.offer(EOF)
        queue = null
    }

    @SuppressLint("MissingPermission")
    private fun run() {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_BYTES * 10),
            )
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            rec?.release()
            if (running) onFailed("cannot open the microphone")
            return
        }
        try {
            rec.startRecording()
            val frame = ByteArray(FRAME_BYTES)
            val recent = ArrayDeque<ByteArray>()
            var floor = 300.0          // running estimate of the room's own noise
            var loud = 0               // how many of the last few frames were speech-loud
            var quiet = 0              // frames of silence since speech was last heard
            var streamed = 0
            var frames = 0
            var peak = 0
            while (running) {
                var got = 0
                while (got < FRAME_BYTES) {
                    val n = rec.read(frame, got, FRAME_BYTES - got)
                    if (n <= 0) {
                        if (running) onFailed("microphone read failed ($n)")
                        return
                    }
                    got += n
                }
                var sum = 0.0
                var i = 0
                while (i < FRAME_BYTES) {
                    val s = (frame[i].toInt() and 0xFF) or (frame[i + 1].toInt() shl 8)
                    sum += s.toDouble() * s
                    if (s > peak) peak = s else if (-s > peak) peak = -s
                    i += 2
                }
                val rms = sqrt(sum / (FRAME_BYTES / 2))
                // A background app is handed pure silence instead of an error. Say so rather
                // than listen to nothing forever.
                if (++frames == SILENCE_CHECK_FRAMES && peak == 0) {
                    if (running) onFailed("the microphone delivers silence")
                    return
                }
                // Each doubling over the room's level is a quarter of the scale: a whisper barely
                // moves it, speech at arm's length fills it.
                if (frames % 3 == 0) {
                    val over = rms / maxOf(floor, 120.0)
                    onLevel((kotlin.math.ln(over) / kotlin.math.ln(2.0) / 4.0).toFloat().coerceIn(0f, 1f))
                }
                val speech = rms > maxOf(MIN_RMS, floor * 3)
                if (!speech) floor = floor * 0.98 + rms * 0.02
                loud = (loud + if (speech) 1 else -1).coerceIn(0, 6)

                if (frames % 250 == 0) Log.d(TAG, "mic: holding, level ${rms.toInt()}, room ${floor.toInt()}, $state")
                val copy = frame.copyOf()
                when (state) {
                    State.IDLE -> {
                        recent.addLast(copy)
                        if (recent.size > PREROLL_FRAMES) recent.removeFirst()
                        if (loud >= 4) {
                            val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: continue
                            val q = LinkedBlockingQueue<ByteArray>(QUEUE_FRAMES)
                            recent.forEach { q.offer(it) }
                            recent.clear()
                            queue = q
                            state = State.STREAMING
                            quiet = 0
                            streamed = 0
                            writer(q, ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]))
                            Log.d(TAG, "mic: speech (level ${rms.toInt()}, room ${floor.toInt()})")
                            onSpeech(pipe[0])
                        }
                    }
                    State.STREAMING -> {
                        queue?.offer(copy)
                        quiet = if (speech) 0 else quiet + 1
                        if (quiet > END_SILENCE_FRAMES || ++streamed > MAX_STREAM_FRAMES) {
                            // End of the sentence: closing the pipe is how the recognizer learns it.
                            endStream()
                            state = State.WAITING
                        }
                    }
                    State.WAITING -> Unit
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }

    /** Writes on a thread of its own, so a recognizer that reads slowly never stalls the microphone. */
    private fun writer(q: LinkedBlockingQueue<ByteArray>, out: OutputStream) {
        Thread({
            try {
                out.use {
                    while (true) {
                        val chunk = q.take()
                        if (chunk === EOF) break
                        it.write(chunk)
                    }
                }
            } catch (_: Exception) {
                // The recognizer closed its end first. Nothing to do.
            }
        }, "automata-mic-pipe").also { it.isDaemon = true }.start()
    }

    companion object {
        const val RATE = 16_000
        private const val TAG = "Automata"
        private const val FRAME_BYTES = 640                 // 20 ms
        private const val PREROLL_FRAMES = 30               // 0.6 s kept from before speech was noticed
        private const val END_SILENCE_FRAMES = 60           // 1.2 s of quiet ends a sentence
        private const val MAX_STREAM_FRAMES = 1500          // 30 s: a sentence, not a radio programme
        private const val QUEUE_FRAMES = 400
        private const val SILENCE_CHECK_FRAMES = 150        // 3 s
        private const val MIN_RMS = 450.0
        private val EOF = ByteArray(0)
    }
}
