@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.automata.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.automata.BuildConfig
import com.automata.R
import com.automata.core.Phase
import com.automata.data.Analytics
import com.automata.data.Settings
import com.automata.llm.LlmClient
import com.automata.llm.Provider
import com.automata.service.AgentBus
import com.automata.service.AutomataAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val Indigo = Color(0xFF4F46E5)
private val Violet = Color(0xFF7C3AED)
private val LightColors = lightColorScheme(
    primary = Indigo,
    secondaryContainer = Color(0xFFE0E7FF),
    onSecondaryContainer = Color(0xFF1E1B4B),
    background = Color(0xFFF6F6FB),
    surface = Color.White,
    surfaceVariant = Color(0xFFEEF0F7),
    outlineVariant = Color(0xFFDADDE8),
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFFA5B4FC),
    secondaryContainer = Color(0xFF312E81),
    onSecondaryContainer = Color(0xFFE0E7FF),
    background = Color(0xFF0F1017),
    surface = Color(0xFF191B25),
    surfaceVariant = Color(0xFF232634),
    outlineVariant = Color(0xFF343848),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Analytics.init(this)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding()) {
                        Screen(onRun = { task ->
                            // Step out of the way first, or the agent's first look at the screen is this screen.
                            moveTaskToBack(true)
                            AutomataAccessibilityService.instance?.submit(task, delayMs = 600)
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun Screen(onRun: (String) -> Unit) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val connected by AgentBus.serviceConnected.collectAsStateWithLifecycle()
    val micOn by AgentBus.micOn.collectAsStateWithLifecycle()
    val status by AgentBus.status.collectAsStateWithLifecycle()
    val log by AgentBus.log.collectAsStateWithLifecycle()
    val busy = status.phase == Phase.THINKING || status.phase == Phase.WORKING

    var micGranted by remember { mutableStateOf(context.hasMic()) }
    // Permissions can change while the app is in the background (Settings, a revoked grant).
    LifecycleStartEffect(Unit) {
        Analytics.appOpened()
        onStopOrDispose { }
    }
    LifecycleResumeEffect(Unit) {
        micGranted = context.hasMic()
        // Opening the app is how a bar the user closed comes back.
        AutomataAccessibilityService.instance?.showBar()
        onPauseOrDispose { }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { micGranted = context.hasMic() }

    // Bumped by the model card whenever something in it is saved, so "ready" is re-read.
    var saves by remember { mutableStateOf(0) }
    val modelReady = remember(saves) { settings.ready() && settings.consented }
    // The screen rearranges itself once a model is chosen, but not under the user's fingers:
    // typing a model name makes it "ready" one letter in. It settles on a deliberate step
    // (picking from the list, agreeing, pressing Done) and unsettles when something is missing.
    var settled by remember { mutableStateOf(modelReady) }
    var modelOpen by remember { mutableStateOf(!modelReady) }
    val onSaved = { deliberate: Boolean ->
        saves++
        val ready = settings.ready() && settings.consented
        if (!ready) {
            settled = false
            modelOpen = true
        } else if (deliberate) {
            settled = true
            modelOpen = false
        }
    }
    val canAsk = connected && settled

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(
            when {
                !canAsk -> "Setup needed" to MaterialTheme.colorScheme.error
                busy -> "Working" to Color(0xFF2563EB)
                micOn -> "Listening" to Color(0xFF16A34A)
                else -> "Ready" to MaterialTheme.colorScheme.primary
            },
        )

        // What the user needs next goes first: the steps still missing while there are any,
        // the box to ask in once there are none.
        if (canAsk) {
            AskPanel(connected, micOn, micGranted, busy, status.text.takeIf { it.isNotBlank() }?.let { "${status.phase.name.lowercase()}: $it" }, onRun)
        }
        if (!canAsk || !micGranted) {
            Panel(if (canAsk) "One more thing" else "Finish setup") {
                if (!canAsk) {
                    Step(
                        done = connected,
                        title = "Turn on the Automata accessibility service",
                        detail = "Lets it read what is on screen and tap, type and scroll for you.",
                        action = "Open settings",
                    ) { context.startActivity(Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
                Step(
                    done = micGranted,
                    title = "Allow the microphone",
                    detail = "Only needed for talking. You can always type instead.",
                    action = "Allow",
                ) { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                // Last, because it is the one done in the panel right below this list.
                if (!canAsk) {
                    Step(
                        done = settled,
                        title = "Choose a model",
                        detail = "Pick a provider below, add its key and agree to what is sent.",
                        action = null,
                    ) {}
                }
            }
        }
        ModelPanel(settings, open = modelOpen, ready = modelReady, onOpen = { modelOpen = true }, onSaved = onSaved)
        BehaviourPanel(settings)

        if (log.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            Panel("Activity", trailing = { TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show") } }) {
                if (open) for (line in log.takeLast(25)) Text(line, style = MaterialTheme.typography.bodySmall)
                else Text(log.last(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AboutPanel()
        Spacer(Modifier.height(72.dp))
    }
}

@Composable
private fun Header(state: Pair<String, Color>) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Indigo, Violet))),
            contentAlignment = Alignment.Center,
        ) {
            // The launcher mark, drawn larger than its box: the artwork keeps a wide empty
            // margin for the launcher's own cropping, which a plain circle does not need.
            Icon(painterResource(R.drawable.ic_launcher_foreground), null, tint = Color.Unspecified, modifier = Modifier.requiredSize(84.dp))
        }
        Column(Modifier.weight(1f)) {
            Text("Automata", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text("Say it. Your phone does it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(state.second.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(state.second))
            Text(state.first, style = MaterialTheme.typography.labelLarge, color = state.second)
        }
    }
}

@Composable
private fun AskPanel(
    connected: Boolean,
    micOn: Boolean,
    micGranted: Boolean,
    busy: Boolean,
    statusLine: String?,
    onRun: (String) -> Unit,
) {
    var task by remember { mutableStateOf("") }
    val run = {
        if (connected && task.isNotBlank()) {
            onRun(task)
            task = ""
        }
    }
    Panel("Ask") {
        OutlinedTextField(
            value = task,
            onValueChange = { task = it },
            placeholder = { Text("What should I do?") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { run() }),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (example in listOf("Open settings and show battery usage", "Open camera and take a photo", "Go home")) {
                AssistChip(onClick = { task = example }, label = { Text(example) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = connected && task.isNotBlank(), onClick = run) { Text("Run") }
            FilledTonalButton(
                // Usable without the permission too: the tap is then what asks for it.
                enabled = connected,
                onClick = {
                    val service = AutomataAccessibilityService.instance ?: return@FilledTonalButton
                    if (micOn) service.stopMic() else service.startMic()
                },
                colors = if (micOn) ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color(0xFFDC2626).copy(alpha = 0.14f), contentColor = Color(0xFFDC2626),
                ) else ButtonDefaults.filledTonalButtonColors(),
            ) {
                Icon(painterResource(R.drawable.ic_agent), null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (micOn) "Stop listening" else "Listen")
            }
            if (busy) OutlinedButton(onClick = { AutomataAccessibilityService.instance?.stopTask() }) { Text("Stop task") }
        }
        if (statusLine != null) Text(statusLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            "On any screen, use the floating bar: Talk keeps listening until you tap it again, Type opens " +
                "the keyboard. Slide the bar up or down if it is in the way, or close it with its small cross; " +
                "it comes back when you open this app.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelPanel(settings: Settings, open: Boolean, ready: Boolean, onOpen: () -> Unit, onSaved: (Boolean) -> Unit) {
    var provider by remember { mutableStateOf(settings.provider) }
    // Everything below belongs to the selected provider and is saved as it changes.
    var url by remember(provider) { mutableStateOf(settings.baseUrl(provider)) }
    var key by remember(provider) { mutableStateOf(settings.apiKey(provider)) }
    var planner by remember(provider) { mutableStateOf(settings.plannerModel(provider)) }
    var decider by remember(provider) { mutableStateOf(settings.deciderModel(provider)) }
    var consented by remember(provider) { mutableStateOf(settings.consented(provider)) }
    var advanced by remember { mutableStateOf(false) }

    var models by remember(provider) { mutableStateOf(emptyList<String>()) }
    var listNote by remember(provider) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf<Job?>(null) }
    val refresh = {
        loading?.cancel()
        loading = scope.launch {
            when {
                url.isBlank() -> { models = emptyList(); listNote = "Enter the server address to load its models." }
                provider.needsKey && key.isBlank() -> { models = emptyList(); listNote = "Add the key to load the model list." }
                else -> {
                    listNote = "Loading models…"
                    try {
                        models = LlmClient(url, key, dialect = provider.dialect).models()
                        listNote = if (models.isEmpty()) "No models listed. Type the name." else "${models.size} models available."
                        // Nothing chosen yet: start on the suggested model, from what this
                        // account really has. A choice the user already made is left alone.
                        if (planner.isBlank()) provider.suggestedPlanner?.pick(models)?.let {
                            planner = it
                            settings.setPlannerModel(provider, it)
                            onSaved(false)
                        }
                        if (decider.isBlank() && !settings.deciderChosen(provider)) provider.suggestedDecider?.pick(models)?.let {
                            decider = it
                            settings.setDeciderModel(provider, it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        models = emptyList()
                        listNote = "Could not load models (${e.message ?: e.javaClass.simpleName}). You can type the name."
                    }
                }
            }
        }
    }
    // A hosted provider's address is fixed, so its key can be tried as soon as typing pauses.
    // A local address is typed by hand: it is only contacted when the list is opened, so a
    // half-typed address is never sent the key.
    LaunchedEffect(provider, if (provider.fixedUrl != null) key else Unit) {
        if (provider.fixedUrl != null) delay(700)
        refresh()
    }

    if (!open) {
        // Chosen and working: one line is enough, and the room goes to asking.
        Panel("Model", trailing = { TextButton(onClick = onOpen) { Text("Change") } }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ProviderGlyph(provider, Modifier.size(28.dp))
                Column {
                    Text(provider.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(planner, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        return
    }

    // Without an address and, where one is needed, a key, there is no list to choose from and
    // nothing useful to type: the model field waits until there is.
    val reachable = url.isNotBlank() && (!provider.needsKey || key.isNotBlank())

    Panel("Model") {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in Provider.entries) {
                ProviderTile(p, selected = p == provider, modifier = Modifier.weight(1f).fillMaxHeight()) {
                    provider = p
                    settings.provider = p
                    Analytics.modelSelected(p.name, settings.plannerModel(p))
                    onSaved(true)
                }
            }
        }

        if (provider.fixedUrl == null) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; settings.setLocalUrl(it); onSaved(false) },
                label = { Text("Server address") },
                placeholder = { Text("https://openrouter.ai/api/v1") },
                supportingText = { Text("Any OpenAI-compatible address: OpenRouter, a company gateway, or Ollama or LM Studio on your own network.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (provider.needsKey || provider.fixedUrl == null || advanced) {
            OutlinedTextField(
                value = key,
                onValueChange = { key = it; settings.setApiKey(provider, it); onSaved(false) },
                label = { Text(provider.keyHint.substringBefore(" (")) },
                supportingText = { Text(provider.keyHint.substringAfter("(", "").removeSuffix(")")) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (reachable) {
            ModelField(
                label = "Model",
                value = planner,
                // Choosing from the list is a decision; typing a name letter by letter is not yet.
                onChange = {
                    planner = it
                    settings.setPlannerModel(provider, it)
                    // A name from the list is a choice; anything else is still being typed.
                    if (it in models) Analytics.modelSelected(provider.name, it)
                    onSaved(it in models)
                },
                models = models,
                note = listOfNotNull(provider.suggestedPlanner?.let { "Suggested: ${it.name} (${it.why})." }, listNote.ifBlank { null })
                    .joinToString(" "),
                onOpen = refresh,
            )
        }
        if (advanced && reachable) {
            ModelField(
                label = "Fast helper model (optional)",
                value = decider,
                onChange = { decider = it; settings.setDeciderModel(provider, it) },
                models = models,
                note = "Sorts what it hears and double-checks risky taps. Small and quick is best." +
                    (provider.suggestedDecider?.let { " Suggested: ${it.name}." } ?: ""),
                onOpen = refresh,
            )
        }
        if (advanced) {
            if (provider == Provider.LOCAL) {
                var skip by remember { mutableStateOf(settings.skipThinking) }
                SwitchRow("Skip model thinking (Qwen-style models; much faster)", skip) {
                    skip = it
                    settings.skipThinking = it
                }
            }
        }
        // Advanced holds the helper model (needs a model list) and, for a local server, an
        // optional key and the thinking switch. With none of those to show, the button would
        // open onto nothing, so it is not offered.
        if (reachable || provider == Provider.LOCAL) {
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced" else "Advanced") }
        }

        if (url.trim().startsWith("http://")) {
            Text(
                "This address is not encrypted. Use it only for a server on your own network: " +
                    "the key and your screen would be readable by anyone on the path.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val where = provider.host.ifBlank { "the server above" }
        Text(
            "While a request runs, Automata sends its text, the list of on-screen elements and, when the " +
                "model asks to look, a screenshot to $where. Password fields are never read, and no screenshot is taken while one is on screen. Speech is turned " +
                "into text by your phone's own speech service.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchRow("I agree to send this to $where", consented) {
            consented = it
            settings.setConsented(provider, it)
            onSaved(true)
        }
        if (ready) Button(onClick = {
            Analytics.modelSelected(provider.name, settings.plannerModel(provider))
            onSaved(true)
        }) { Text("Done") }
    }
}

@Composable
private fun ProviderTile(p: Provider, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        ProviderGlyph(p, Modifier.size(34.dp))
        Text(
            p.label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/**
 * A text field with the server's models as a drop-down. Still a text field: a server with no
 * /models route (or one that is down right now) must not lock the setting.
 */
@Composable
private fun ModelField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    models: List<String>,
    note: String,
    onOpen: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it; if (it) onOpen() },
    ) {
        val typed = value.trim()
        val known = typed.isBlank() || models.any { it == typed || it == "$typed:latest" }
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            placeholder = { Text("Pick from the list") },
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            supportingText = when {
                !known && models.isNotEmpty() ->
                    ({ Text("\"$typed\" is not offered here. Pick one from the list.", color = MaterialTheme.colorScheme.error) })
                note.isBlank() -> null
                else -> ({ Text(note) })
            },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable),
        )
        // What is typed narrows the list, unless it already is one of the names. A name the
        // server does not have at all (left over from another server) hides nothing.
        val shown = if (known) models else models.filter { it.contains(typed, true) }.ifEmpty { models }
        ExposedDropdownMenu(expanded = expanded && shown.isNotEmpty(), onDismissRequest = { expanded = false }) {
            shown.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = { onChange(name); expanded = false },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

@Composable
private fun BehaviourPanel(settings: Settings) {
    var wild by remember { mutableStateOf(settings.goWild) }
    var seconds by remember { mutableStateOf(settings.autoAllowSeconds) }
    var askRisk by remember { mutableStateOf(settings.askDeciderAboutRisk) }

    Panel("Behaviour") {
        SwitchRow("Go wild", wild) {
            wild = it
            settings.goWild = it
        }
        Text(
            if (wild) {
                "When Automata would stop to ask you (send this? delete that? change this setting?) it " +
                    "shows the question, counts down and goes ahead by itself. Tap Cancel in time to stop it."
            } else {
                "Automata stops and asks before anything that looks like sending, paying, deleting or " +
                    "changing a setting, and does nothing until you answer."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (wild) {
            Text("Goes ahead after $seconds seconds", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = seconds.toFloat(),
                onValueChange = {
                    seconds = it.roundToInt()
                    settings.autoAllowSeconds = seconds
                },
                valueRange = Settings.AUTO_ALLOW_MIN.toFloat()..Settings.AUTO_ALLOW_MAX.toFloat(),
                steps = Settings.AUTO_ALLOW_MAX - Settings.AUTO_ALLOW_MIN - 1,
            )
            Text(
                "Nobody is asked twice: with the microphone on, something overheard can be sent, paid or " +
                    "deleted before you look at the screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        SwitchRow("Double-check each tap with the helper model", askRisk) {
            askRisk = it
            settings.askDeciderAboutRisk = it
        }
        Text(
            "Either way it never types passwords and never answers Android's own permission or install prompts.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Version and, in builds that report usage counts, the switch for them. Folded away: it is
 * something to find when wanted, not something to pass on the way to every other setting.
 */
@Composable
private fun AboutPanel() {
    var open by remember { mutableStateOf(false) }
    // Nothing to unfold in a build that reports nothing.
    val more: (@Composable () -> Unit)? =
        if (Analytics.available) ({ TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "More") } }) else null
    Panel("About", trailing = more) {
        Text(
            "Automata ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (open && Analytics.available) {
            var share by remember { mutableStateOf(Analytics.allowed) }
            SwitchRow("Share anonymous usage counts", share) {
                share = it
                Analytics.allowed = it
            }
            Text(
                "How often the app is opened and requests are run, and which model is chosen. Never what you " +
                    "ask, what is on your screen, or your key.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Panel(title: String, trailing: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
        content()
    }
}

@Composable
private fun Step(done: Boolean, title: String, detail: String, action: String?, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val tint = if (done) Color(0xFF16A34A) else MaterialTheme.colorScheme.outline
        Box(
            Modifier.size(26.dp).clip(CircleShape).background(tint.copy(alpha = if (done) 1f else 0.18f)),
            contentAlignment = Alignment.Center,
        ) { if (done) Text("✓", color = Color.White, style = MaterialTheme.typography.labelLarge) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!done) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!done && action != null) FilledTonalButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun Context.hasMic(): Boolean =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
