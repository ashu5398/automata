package com.automata.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.automata.core.ActivityLog
import com.automata.core.Agent
import com.automata.core.AgentConfig
import com.automata.core.Command
import com.automata.core.Decider
import com.automata.core.Device
import com.automata.core.ExecResult
import com.automata.core.Control
import com.automata.core.Heard
import com.automata.core.InstantCommands
import com.automata.core.SelfCommands
import com.automata.core.MidTask
import com.automata.core.Phase
import com.automata.core.Snapshot
import com.automata.core.Target
import com.automata.data.Analytics
import com.automata.data.Settings
import com.automata.llm.LlmClient
import com.automata.llm.Provider
import com.automata.overlay.BarAction
import com.automata.overlay.OverlayController
import com.automata.perception.AppResolver
import com.automata.perception.ScreenSnapshot
import com.automata.perception.ScreenTree
import com.automata.perception.toFrameJpeg
import com.automata.ui.MainActivity
import com.automata.voice.VoiceInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The agent's hands and eyes. It reads the screen, runs commands, hosts the overlay and owns the
 * running request. The loop itself lives in [Agent] and only knows this class as a [Device].
 */
class AutomataAccessibilityService : AccessibilityService(), Device {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private lateinit var settings: Settings
    private lateinit var apps: AppResolver
    private lateinit var executor: Executor
    private lateinit var overlay: OverlayController
    private lateinit var voice: VoiceInput

    override val ownPackage: String get() = packageName

    override fun onServiceConnected() {
        settings = Settings(this)
        Analytics.init(this)
        apps = AppResolver(this)
        // The bar steps aside for the agent's touches (see execute), so nothing of ours is in the way.
        executor = Executor(this, apps)
        voice = VoiceInput(
            this,
            // While a task runs the chip belongs to the task; half-heard words must not replace it.
            onPartial = {
                // Words are arriving while a request runs: hold its next step until they are
                // finished and understood. Each new word pushes the hold a little further.
                if (busy()) hold(HEARING_HOLD_MS) else AgentBus.post(Phase.LISTENING, it)
            },
            onFinal = { heard(it) },
            onLevel = { overlay.setMicLevel(it) },
            onStopped = { why ->
                AgentBus.micOn.value = false
                overlay.setMic(false)
                if (why != null) AgentBus.post(Phase.ERROR, why)
                else if (!busy()) AgentBus.post(Phase.IDLE, "Mic off.")
            },
        )
        overlay = OverlayController(this) { action ->
            when (action) {
                BarAction.TALK -> if (voice.listening) voice.stop() else startMic()
                BarAction.TYPE -> typeRequest()
                BarAction.OPEN -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                BarAction.PAUSE -> if (busy()) AgentBus.paused.value = true
                BarAction.RESUME -> AgentBus.paused.value = false
                BarAction.STOP -> stopTask()
                // Putting the bar away puts the microphone away with it: nothing should be
                // listening that the user can no longer see.
                BarAction.HIDE -> {
                    voice.stop()
                    settings.barClosed = true
                    ActivityLog.line("Bar closed by user")
                    Analytics.overlayClosed()
                    overlay.setPutAway(true)
                }
                // Answered inside the overlay, which hands the answer to whoever asked.
                BarAction.CANCEL, BarAction.ALLOW -> Unit
            }
        }
        overlay.show()
        ActivityLog.line("Service connected; bar " + if (settings.barClosed) "stays closed" else "shown")
        if (settings.barClosed) overlay.setPutAway(true)
        // System broadcasts only; nothing outside the system needs to reach this receiver.
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            screenEvents,
            android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        main.post(placeBar)
        scope.launch {
            AgentBus.status.collect {
                if (it.phase == Phase.WORKING) lastStep = it.text
                overlay.render(it)
            }
        }
        scope.launch { AgentBus.paused.collect { overlay.setPaused(it) } }
        scope.launch {
            var held = false
            AgentBus.paused.collect { now ->
                val id = requestId
                if (id != null && now != held) if (now) Analytics.requestPaused(id) else Analytics.requestResumed(id)
                held = now
            }
        }
        scope.launch { AgentBus.task.collect { overlay.setTask(it) } }
        instance = this
        AgentBus.serviceConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // The planner reads the screen on demand, once per step. Events only tell the bar when
        // the layout under it may have changed: a new screen, a keyboard, a field taking focus.
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            -> {
                main.removeCallbacks(placeBar)
                main.postDelayed(placeBar, BAR_PLACE_MS)
            }
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val placeBar = Runnable { placeBar() }

    /** Brings the bar back after the user closed it. Opening the app does this. */
    fun showBar() {
        if (!::overlay.isInitialized) return
        if (settings.barClosed) ActivityLog.line("Bar back: app opened")
        settings.barClosed = false
        overlay.setPutAway(false)
        main.post(placeBar)
    }

    /** Off the lock screen altogether; elsewhere, clear of the keyboard and of anywhere to type. */
    private fun placeBar() {
        if (!::overlay.isInitialized) return
        val isLocked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        overlay.setLocked(isLocked)
        if (isLocked) {
            // A locked phone is not being used: stop listening, and nothing can be tapped anyway.
            if (voice.listening) voice.stop()
            return
        }
        if (!overlay.shown) return
        val inTheWay = ArrayList<android.graphics.Rect>()
        runCatching {
            for (w in windows) {
                if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    inTheWay += android.graphics.Rect().also { w.getBoundsInScreen(it) }
                }
            }
            // Every visible text field on the screen in front, not only the focused one: a chat
            // box sits at the bottom of the screen whether or not it is being typed in.
            val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            rootInActiveWindow?.takeIf { it.packageName != packageName }?.let { queue += it }
            var seen = 0
            while (queue.isNotEmpty() && seen++ < BAR_SCAN_NODES) {
                val node = queue.removeFirst()
                if (node.isEditable && node.isVisibleToUser) {
                    inTheWay += android.graphics.Rect().also { node.getBoundsInScreen(it) }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { queue += it }
            }
        }
        overlay.keepClearOf(inTheWay)
    }

    private val screenEvents = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            main.removeCallbacks(placeBar)
            main.postDelayed(placeBar, BAR_PLACE_MS)
        }
    }

    override fun onInterrupt() = stopTask()

    override fun onDestroy() {
        instance = null
        AgentBus.serviceConnected.value = false
        runCatching { unregisterReceiver(screenEvents) }
        main.removeCallbacksAndMessages(null)
        if (::voice.isInitialized) voice.destroy()
        if (::overlay.isInitialized) overlay.remove()
        scope.cancel()
        super.onDestroy()
    }

    private fun busy() = job?.isActive == true

    /** The running request's id for usage counts, and how each waiting request was given. */
    private var requestId: String? = null
    private val sources = HashMap<String, String>()

    @Volatile private var lastExchange = ""
    @Volatile private var lastAt = 0L
    @Volatile private var lastStep = ""          // the last thing the running request did, in words
    private val steered = java.util.concurrent.CopyOnWriteArrayList<String>()

    /**
     * The last request and how it ended, while that is still fresh in the room. A request the
     * user stopped is remembered too, with what was being done when they stopped it: "a
     * different one" straight after only means something next to the one just turned down.
     */
    private fun earlier(): String =
        if (lastExchange.isBlank() || android.os.SystemClock.elapsedRealtime() - lastAt > FOLLOW_UP_MS) "" else lastExchange

    private fun remember(task: String, ending: String) {
        val more = if (steered.isEmpty()) "" else "\nWhile it ran the user added: " + steered.joinToString("; ")
        lastExchange = "User asked: $task$more\n$ending"
        lastAt = android.os.SystemClock.elapsedRealtime()
    }

    fun startMic() {
        if (voice.listening) return
        // Not allowed yet: ask, instead of failing. Listening starts from there on a yes.
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startActivity(
                Intent(this, com.automata.ui.MicPermissionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
            return
        }
        voice.start()
        if (voice.listening) {
            AgentBus.micOn.value = true
            overlay.setMic(true)
            if (!busy()) AgentBus.post(Phase.LISTENING, "Listening. Say what you need.")
        }
    }

    fun stopMic() = voice.stop()

    private fun typeRequest() {
        // Give the keyboard time to leave before the agent takes its first look at the screen.
        // Typed while the agent waits on a question, it is the answer, not a new request.
        overlay.showInput { text -> if (awaiting?.complete(text) != true) submit(text, delayMs = 500) }
    }

    /**
     * A finished sentence from the mic.
     *
     * With nothing running it is checked for being a request at all, since an open microphone
     * also hears the room, and then runs. During a request it is one of four things, and the
     * user is told at once which it was taken for: a stop, a word about the request under way
     * (handed to it before its next step), a different request (queued), or not for us.
     */
    private fun heard(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        ActivityLog.heard(said)
        // About Automata itself, and plain enough to act on at once. Never the planner's business.
        SelfCommands.parse(said, busy(), AgentBus.paused.value)?.let {
            control(it, said)
            return
        }
        scope.launch {
            if (busy()) {
                val task = currentTask
                // Sorting the sentence takes a model call. The request waits for the verdict.
                hold(SORTING_HOLD_MS)
                val kind = try {
                    withContext(Dispatchers.Default) {
                        val doing = asked?.let { "It asked the user \"$it\" and is waiting for the answer" } ?: lastStep
                    runCatching { decider().midTask(said, task, doing) }.getOrNull()
                    }
                } finally {
                    holdUntil = 0L
                }
                // The request it was judged against may have ended while the judging ran.
                if (!busy() || currentTask != task) {
                    if (kind != MidTask.IGNORE && kind != MidTask.STOP) submit(said, source = "mic")
                    return@launch
                }
                // The agent is waiting on a question: unless this was clearly something else,
                // it is the answer, and goes straight back to the step that asked.
                val waiting = awaiting
                if (waiting != null && (kind == MidTask.STEER || kind == null)) {
                    steered.add(said)
                    note("answer", said)
                    waiting.complete(said)
                    return@launch
                }
                when (kind) {
                    MidTask.MIC_OFF -> control(Control.MIC_OFF, said)
                    MidTask.PAUSE -> control(Control.PAUSE, said)
                    MidTask.RESUME -> control(Control.RESUME, said)
                    MidTask.STOP -> stopTask(said)
                    MidTask.STEER -> {
                        steering.add(said)
                        steered.add(said)
                        note("steer", said)
                        overlay.notice("Got it: $said")
                    }
                    MidTask.IGNORE -> note("ignored", said)
                    // A different request, or no clear answer: it waits its turn, and says so.
                    MidTask.NEW, null -> {
                        submit(said, source = "mic")
                        overlay.notice("Next up: $said")
                    }
                }
                return@launch
            }
            // The built-in commands (scroll down, go back, open an app) need no second opinion.
            val instant = InstantCommands.parse(said) { apps.resolve(it) != null } != null
            val kind = if (instant) Heard.REQUEST else withContext(Dispatchers.Default) {
                // No model, or no clear answer: take it as a request, as a tap-to-talk would.
                runCatching { decider().idle(said, earlier()) }.getOrNull() ?: Heard.REQUEST
            }
            when (kind) {
                Heard.MIC_OFF -> {
                    control(Control.MIC_OFF, said)
                    return@launch
                }
                Heard.OTHER -> {
                    note("ignored", said)
                    return@launch
                }
                Heard.REQUEST -> Unit
            }
            if (voice.listening || busy()) submit(said, source = "mic")
        }
    }

    /** Does to Automata itself what the user asked, and says so where they are looking. */
    private fun control(what: Control, said: String) {
        note(what.name.lowercase(), said)
        when (what) {
            // Only the microphone: a request that is running carries on.
            Control.MIC_OFF -> voice.stop()
            Control.PAUSE -> if (busy()) AgentBus.paused.value = true
            Control.RESUME -> AgentBus.paused.value = false
            Control.STOP -> stopTask(said)
        }
    }

    private fun note(kind: String, said: String) {
        ActivityLog.line("-> $kind: \"$said\"")
        android.util.Log.i("Automata", "== heard ($kind): $said")
        AgentBus.log.value = (AgentBus.log.value + "$kind: $said").takeLast(80)
    }

    @Volatile private var currentTask = ""
    private val steering = java.util.concurrent.ConcurrentLinkedQueue<String>()

    @Volatile private var awaiting: kotlinx.coroutines.CompletableDeferred<String>? = null
    @Volatile private var asked: String? = null

    override suspend fun ask(question: String): String? {
        val waiting = kotlinx.coroutines.CompletableDeferred<String>()
        awaiting = waiting
        asked = question
        AgentBus.post(Phase.WORKING, question)
        withContext(Dispatchers.Main) { overlay.showAsk(question) }
        return try {
            val answer = withTimeoutOrNull(ASK_TIMEOUT_MS) { waiting.await() }
            // A typed answer leaves a keyboard on screen for a moment; let it go first.
            if (answer != null) delay(500)
            answer
        } finally {
            awaiting = null
            asked = null
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { overlay.hideAsk() }
        }
    }

    @Volatile private var holdUntil = 0L

    private fun hold(ms: Long) {
        holdUntil = maxOf(holdUntil, android.os.SystemClock.elapsedRealtime() + ms)
    }

    override suspend fun hearOut() {
        // Never for long: a TV in the room must slow a request down, not stop it.
        val giveUp = android.os.SystemClock.elapsedRealtime() + MAX_HOLD_MS
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now >= holdUntil || now >= giveUp) return
            delay(80)
        }
    }

    override fun steering(): List<String> {
        val out = ArrayList<String>()
        while (true) out += steering.poll() ?: break
        return out
    }

    /**
     * Runs a request, or queues it behind the one that is running: requests are carried out in
     * the order they were given. [delayMs] lets the caller's own UI get out of the way first.
     */
    /** [source]: "mic" when it was spoken, "text" when it was typed. Only counted, never judged. */
    fun submit(task: String, delayMs: Long = 0, source: String = "text") {
        val text = task.trim()
        if (text.isEmpty()) return
        // A request needs its Stop button: the bar comes back even if it was put away.
        if (::overlay.isInitialized && settings.barClosed) {
            ActivityLog.line("Bar back: a request started")
            settings.barClosed = false
            overlay.setPutAway(false)
        }
        // Typed, the same sentences mean the same thing.
        SelfCommands.parse(text, busy(), AgentBus.paused.value)?.let {
            control(it, text)
            return
        }
        if (busy()) {
            AgentBus.queue.value = AgentBus.queue.value + text
            sources[text] = source
            ActivityLog.line("-> queued (${AgentBus.queue.value.size}): \"$text\"")
            android.util.Log.i("Automata", "== queued (${AgentBus.queue.value.size}): $text")
            AgentBus.log.value = (AgentBus.log.value + "queued: $text").takeLast(80)
            return
        }
        start(text, delayMs, source)
    }

    private fun start(text: String, delayMs: Long, source: String) {
        val id = java.util.UUID.randomUUID().toString()
        requestId = id
        Analytics.requestStarted(id, source, settings.goWild)
        currentTask = text
        AgentBus.task.value = text
        ActivityLog.line("Start \"$text\"")
        steering.clear()
        steered.clear()
        lastStep = ""
        job = scope.launch(Dispatchers.Default) {
            try {
                delay(delayMs)
                agent().run(text, earlier())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AgentBus.post(Phase.ERROR, e.message ?: e.javaClass.simpleName)
            }
            // Reached only when the request ran to its own end; a stop by the user cancels above.
            if (requestId == id) {
                requestId = null
                if (AgentBus.status.value.phase == Phase.ERROR) Analytics.requestFailed(id) else Analytics.requestCompleted(id)
            }
            // How it ended is what the next thing said may be answering.
            remember(text, "Assistant said: ${AgentBus.status.value.text.ifBlank { "(nothing)" }}")
            // Still inside the job, so anything heard right now queues instead of racing this.
            withContext(Dispatchers.Main) {
                val next = AgentBus.queue.value.firstOrNull() ?: return@withContext
                AgentBus.queue.value = AgentBus.queue.value.drop(1)
                // Long enough to read how the last one ended before the next takes the chip.
                start(next, BETWEEN_TASKS_MS, sources.remove(next) ?: "text")
            }
        }
    }

    /** Stops the running request and drops the ones waiting behind it: stop means stop. */
    fun stopTask(said: String? = null) {
        // Before anything else: letting go of a held request below is not the user resuming it.
        requestId?.let { if (job?.isActive == true) Analytics.requestStoppedByUser(it) }
        requestId = null
        sources.clear()
        AgentBus.queue.value = emptyList()
        AgentBus.paused.value = false
        steering.clear()
        if (job?.isActive == true) {
            remember(
                currentTask,
                "The user stopped it" + (if (said != null) ", saying \"$said\"" else "") +
                    (if (lastStep.isNotBlank()) ", when the assistant was last: $lastStep" else "") +
                    ". It was not finished, and what it had chosen so far is not what the user wants.",
            )
            job?.cancel()
            ActivityLog.line("Stopped by user" + (said?.let { " (\"$it\")" } ?: ""))
            AgentBus.post(Phase.IDLE, "Stopped.")
        }
        overlay.hideConfirm()
        overlay.hideCursor()
    }

    // No client until the user has agreed to what is sent and a model is chosen: instant commands
    // still work, and anything that needs a model stops with a message instead of sending a screen.
    private fun llm(): LlmClient? {
        val provider = settings.provider
        if (!settings.consented || !settings.ready(provider)) return null
        // The think-skipping prefill is a workaround for local Qwen-style models only.
        return LlmClient(settings.baseUrl, settings.apiKey, provider == Provider.LOCAL && settings.skipThinking, provider.dialect)
    }

    private fun decider(llm: LlmClient? = llm()) = Decider(llm, settings.deciderModel, settings.plannerModel)

    private fun agent(): Agent {
        val llm = llm()
        return Agent(
            device = this,
            llm = llm,
            decider = decider(llm),
            config = AgentConfig(
                plannerModel = settings.plannerModel,
                mode = settings.mode,
                askDeciderAboutRisk = settings.askDeciderAboutRisk,
            ),
        )
    }

    // ---- Device ----

    override fun snapshot(): Snapshot = ScreenTree.capture(this)

    /**
     * Compares two frames on a coarse grid. A grid cell averages away the clock ticking over and
     * JPEG noise, while a moved ball, a new card or a pressed button shifts several cells.
     */
    override fun sameFrame(a: ByteArray, b: ByteArray): Boolean {
        fun small(bytes: ByteArray): IntArray? {
            val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val s = android.graphics.Bitmap.createScaledBitmap(bmp, GRID_W, GRID_H, true)
            return IntArray(GRID_W * GRID_H).also { s.getPixels(it, 0, GRID_W, 0, 0, GRID_W, GRID_H) }
        }
        val x = small(a) ?: return false
        val y = small(b) ?: return false
        var changed = 0
        for (i in x.indices) {
            val p = x[i]
            val q = y[i]
            val d = maxOf(
                kotlin.math.abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)),
                kotlin.math.abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)),
                kotlin.math.abs((p and 0xFF) - (q and 0xFF)),
            )
            if (d > 24 && ++changed >= 2) return false
        }
        return true
    }

    /**
     * A password field is showing in the app in front. Its text is already kept out of the element
     * list; a screenshot would undo that whenever the app shows the characters (a "show password"
     * eye, or the last typed letter), so no screenshot is taken of such a screen at all.
     */
    private fun passwordOnScreen(): Boolean {
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        for (w in windows) {
            if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) w.root?.let { queue += it }
        }
        if (queue.isEmpty()) rootInActiveWindow?.let { queue += it }
        var seen = 0
        while (queue.isNotEmpty() && seen++ < PASSWORD_SCAN_NODES) {
            val node = queue.removeFirst()
            if (node.isPassword && node.isVisibleToUser) return true
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue += it }
        }
        return false
    }

    override suspend fun frame(): ByteArray? {
        if (withContext(Dispatchers.Main) { passwordOnScreen() }) {
            ActivityLog.line("No screenshot: a password field is on screen")
            return null
        }
        // The planner should see the app, not our bar and toast lying over it.
        withContext(Dispatchers.Main) { overlay.hideForCapture(true) }
        delay(CAPTURE_CLEAR_MS)
        return try {
            screenshotJpeg()
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { overlay.hideForCapture(false) }
        }
    }

    override suspend fun checkpoint(): Boolean {
        if (!AgentBus.paused.value) return false
        AgentBus.paused.first { !it }
        return true
    }

    /**
     * The accessibility service's own screenshot: no recording session, no consent dialog each
     * time. The system limits how often it may be called, which suits one frame per step.
     */
    private suspend fun screenshotJpeg(): ByteArray? = suspendCancellableCoroutine { cont ->
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            Dispatchers.Default.asExecutorCompat(),
            object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val jpeg = runCatching {
                        val buffer = result.hardwareBuffer
                        // Hardware bitmaps cannot be scaled or compressed directly; copy to software first.
                        val bitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                        buffer.close()
                        bitmap?.toFrameJpeg()
                    }.getOrNull()
                    if (cont.isActive) cont.resume(jpeg)
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            },
        )
    }

    override fun target(cmd: Command, snap: Snapshot): Target? = executor.target(cmd, snap as ScreenSnapshot)

    override suspend fun execute(cmd: Command, snap: Snapshot): ExecResult {
        // The agent's taps and swipes are real touches. Let them through the bar for as long as
        // the command takes, or one aimed under it would land on Stop.
        withContext(Dispatchers.Main) { overlay.passThrough(true) }
        // The pointer goes first and the action follows when it arrives, so the user sees where
        // it is headed. The travel time doubles as the wait for the bar to step aside.
        val p = executor.point(cmd, snap as ScreenSnapshot)
        if (p != null) {
            withTimeoutOrNull(CURSOR_MAX_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        overlay.moveCursor(p.x, p.y) { if (cont.isActive) cont.resume(Unit) }
                    }
                }
            }
        } else {
            delay(PASS_THROUGH_MS)
        }
        return try {
            executor.execute(cmd, snap as ScreenSnapshot)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { overlay.passThrough(false) }
        }
    }

    override fun point(cmd: Command, snap: Snapshot) {
        val p = executor.point(cmd, snap as ScreenSnapshot) ?: return
        scope.launch { overlay.moveCursor(p.x, p.y) }
    }

    override suspend fun settle() {
        // The pointer stays where it acted until it is sent somewhere else; a screenshot hides it
        // for its own instant (see frame).
        delay(SETTLE_MS)
    }

    override suspend fun confirm(prompt: String): Boolean {
        val auto = if (settings.goWild) settings.autoAllowSeconds else null
        AgentBus.post(Phase.WORKING, if (auto != null) "Going ahead in $auto s unless you cancel" else "Waiting for you")
        val answer = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    overlay.showConfirm(prompt, auto) { if (cont.isActive) cont.resume(it) }
                }
            }
        }
        withContext(Dispatchers.Main) { overlay.hideConfirm() }
        // No answer is a no.
        return answer == true
    }

    override fun appExists(name: String): Boolean = apps.resolve(name) != null

    override fun status(phase: Phase, text: String) = AgentBus.post(phase, text)

    companion object {
        private const val GRID_W = 32
        private const val GRID_H = 64
        private const val SETTLE_MS = 700L
        private const val CAPTURE_CLEAR_MS = 90L
        private const val PASS_THROUGH_MS = 90L
        private const val CURSOR_MAX_MS = 900L
        private const val BETWEEN_TASKS_MS = 1500L
        private const val BAR_PLACE_MS = 220L
        private const val BAR_SCAN_NODES = 400
        private const val PASSWORD_SCAN_NODES = 3000
        private const val ASK_TIMEOUT_MS = 120_000L
        private const val HEARING_HOLD_MS = 2200L
        private const val SORTING_HOLD_MS = 9000L
        private const val MAX_HOLD_MS = 10_000L
        private const val FOLLOW_UP_MS = 180_000L
        private const val CONFIRM_TIMEOUT_MS = 30_000L

        @Volatile var instance: AutomataAccessibilityService? = null
            private set
    }
}

private fun kotlinx.coroutines.CoroutineDispatcher.asExecutorCompat(): java.util.concurrent.Executor =
    java.util.concurrent.Executor { command -> dispatch(kotlin.coroutines.EmptyCoroutineContext, command) }
