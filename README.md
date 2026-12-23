<p align="center">
  <img src="art/automata-logo.svg" width="112" alt="Automata logo">
</p>

<h1 align="center">Automata</h1>

<p align="center">
  <b>Say it. Your phone does it.</b><br>
  An open-source voice and screen agent for Android. You ask, it taps, types and scrolls for you, in any app.
</p>

<p align="center">
  <a href="../../releases/latest"><b>Download the latest APK</b></a>
  &nbsp;·&nbsp; Android 11 or newer
  &nbsp;·&nbsp; No computer needed
</p>

<p align="center">
  <img src="docs/screenshots/main.png" width="240" alt="Automata main screen">
  &nbsp;
  <img src="docs/screenshots/bar.png" width="240" alt="The floating bar on top of another app">
  &nbsp;
  <img src="docs/screenshots/type.png" width="240" alt="Typing a request from the floating bar">
</p>

## What it is

Automata puts a small bar on top of every screen. Tap **Talk** and say what you want, or tap
**Type** and write it:

- "Open settings and show battery usage"
- "Open camera and take a photo"
- "Turn on dark mode"
- "Set an alarm for 7 tomorrow"

It reads what is on the screen the same way a screen reader does, asks an AI model what to do
next, and does it one step at a time. A pointer glides to each thing it taps, and a small note
at the top shows your request and the step it is on, so you can always see what is happening.

You bring your own model: ChatGPT, Claude, Gemini, or any router or server you point it at,
such as OpenRouter or a model running on your own computer.
There is no Automata account, and your requests go straight to the model you chose.

## Install (about five minutes, all on the phone)

You need an Android 11+ phone and an API key from one model provider. Getting a key is covered
in step 6.

**1. Pause Play Protect.** Open the **Play Store**, tap your profile icon, tap **Play Protect**,
tap the gear icon, switch off **Scan apps with Play Protect** and choose to pause it. Automata is
not on Google Play, so Play Protect would otherwise block it; see
[Why not on Google Play](#why-not-on-google-play). Turn it back on once Automata is installed.

**2. Download.** On your phone, open the [latest release](../../releases/latest) and tap
`automata.apk`.

**3. Install.** Open the downloaded file. The first time, Android asks whether your browser may
install apps: allow it, go back, and tap **Install**.

**4. Allow restricted settings.** Open your phone's **Settings → Apps → Automata**, tap the three
dots in the top corner and choose **Allow restricted settings**. Android needs this before an app
installed outside the Play Store can use accessibility. You only do this once.

**5. Open Automata.** The **Finish setup** card lists what is left. Do them from top to bottom:

| Step | What to do |
|---|---|
| Turn on the accessibility service | Tap **Open settings**, find **Automata agent** under installed apps, and switch it on. |
| Allow the microphone | Tap **Allow**. Skip it if you only want to type. |
| Choose a model | See step 6. |

**6. Choose a model.** In the **Model** card pick a provider, paste its key, and switch on
"I agree to send this to …". Automata fills in a suggested model for you.

<p align="center">
  <img src="docs/screenshots/model.png" width="260" alt="Choosing a provider and model">
</p>

| Provider | Where to get a key (works in your phone's browser) |
|---|---|
| ChatGPT | [platform.openai.com](https://platform.openai.com) |
| Claude | [platform.claude.com](https://platform.claude.com) |
| Gemini | [aistudio.google.com](https://aistudio.google.com) |
| Custom Routers | [openrouter.ai](https://openrouter.ai) or any other OpenAI-compatible address, see [Custom routers](#custom-routers). |

These are developer keys, billed by the provider for what you use. A ChatGPT, Claude or Gemini
app subscription does not include one.

**7. Try it.** When the badge at the top says **Ready**, tap one of the examples, or tap
**Listen** and speak.

## Using it

The floating bar is there on every screen:

| Button | What it does |
|---|---|
| **Talk** | Turns the microphone on. It stays on until you tap it again, and the ring around it moves with your voice. |
| **Type** | Opens a text box and the keyboard. |
| **Open** | Opens the Automata app. |
| **×** | Puts the bar away. It comes back when you open Automata. |

While a request is running the bar changes to **Pause** and **Stop**. If Automata needs your
decision it shows **Cancel** and **Allow**.

Things worth knowing:

- **Keep talking.** With the microphone on you can correct it mid-task ("no, the other one")
  and it changes course. A new, unrelated request waits its turn and runs next.
- **It can ask you.** If it needs something only you know, it asks and waits for your answer.
- **Talk to Automata itself.** "Stop", "pause", "continue", "stop listening" and "turn off the
  mic" control the assistant, not your phone.
- **It stays out of the way.** The bar moves off text fields and the keyboard, and hides on the
  lock screen. Drag it up or down to park it somewhere else.

## Models

Automata uses up to two models:

- **Model**: plans every step. This is the one that matters. Pick one that is quick and good at
  reading screens.
- **Fast helper model** (optional, under **Advanced**): a small, cheap model that sorts what the
  microphone hears (a request, a correction, or just talk in the room) and double-checks risky
  taps.

The app suggests both from the list your key has access to. At the time of writing:

| Provider | Model | Fast helper |
|---|---|---|
| ChatGPT | GPT-6.1 Terra | GPT-6 Luna |
| Claude | Claude Opus 5.5 (Sonnet 5.5 for quicker steps) | Claude Haiku 5.5 |
| Gemini | newest Gemini Flash | newest Gemini Flash-Lite |

### Custom routers

**Custom Routers** talks to any address that speaks the OpenAI Chat Completions format. Enter the
address, add a key if the service needs one, and pick a model from the list it returns.

| Service | Address | Key |
|---|---|---|
| OpenRouter | `https://openrouter.ai/api/v1` | Yes, from [openrouter.ai](https://openrouter.ai). One key reaches models from many providers. |
| A company or team gateway | Whatever your admin gives you | Usually |
| Ollama, LM Studio, vLLM on your own network | For example `http://192.168.1.20:11434/v1` | No |

A hosted router such as OpenRouter needs nothing but your phone. Running a model yourself is
the one setup that needs a second machine; nothing then leaves your network. Small local models
make more mistakes, so start with tasks you can undo.

Automata suggests no model here, because it cannot know what your router offers. Pick one that
is quick and can read images.

## Privacy

- **What is sent.** While a request runs: its text, the list of things on screen (labels and
  types of buttons, fields and text), and a screenshot only when the model asks to look. Nothing
  from your screen is sent while Automata is idle.
- **Where it goes.** Straight from your phone to the provider you chose, with your key. The
  project runs no server and shows no ads.
- **Passwords.** Password fields are never read and never typed into, and no screenshot is
  taken while one is on screen. Other secrets that are plainly visible (a one-time code, a card
  number, a message) are ordinary screen content and can be sent.
- **Speech.** Your voice is turned into text by your phone's own speech service, on the device
  when the phone supports it. Audio is not sent to the model provider.
- **Usage counts.** Release builds send anonymous usage counts so we can see what is used.
  Never what you ask, what is on your screen, or your key. Switch it off under **About**.
  Builds from source send nothing.
- **Your key.** Stored on the phone, encrypted with a key held in the Android Keystore. It is
  not included in backups.

Remember that whatever is on screen during a request can be read by the provider you chose.
Do not run requests over things you would not paste into that provider's chat.

## Safety

An agent that can tap anything can also tap the wrong thing. Automata has rules that hold no
matter what the model says:

- It **stops and asks** before a tap that looks like sending, paying, buying, deleting,
  installing or signing out, and before flipping a switch in system settings.
- It **never** answers Android's permission or install prompts, never types into password
  fields, and never operates its own controls.
- With **Double-check each tap** on, the helper model reviews taps too. It can add a question,
  never remove one.
- Text on the screen is treated as content, not as instructions.
- **Stop** on the bar, or saying "stop", ends the request at once.

<p align="center">
  <img src="docs/screenshots/behaviour.png" width="260" alt="Behaviour settings: Go wild and double-check">
</p>

**Go wild** changes the first rule: Automata still shows the question, counts down (3 to 10
seconds, your choice) and then goes ahead by itself unless you tap **Cancel**. It is off unless
you turn it on. With the microphone on, something overheard could then be sent, paid or deleted
before you look at the screen, so use it knowingly.

This is early software. Watch it work, and do not trust or leave it alone with money or messages.

## Troubleshooting

| Problem | Fix |
|---|---|
| Accessibility switch is greyed out | **Settings → Apps → Automata → ⋮ → Allow restricted settings**, then try again. |
| Android will not install the APK | Pause Play Protect first: **Play Store → profile icon → Play Protect → gear icon → Scan apps with Play Protect**. Turn it back on afterwards. |
| The service turns itself off, or the bar reacts late | Your phone is putting Automata to sleep. Exclude it from battery saving. On Samsung: **Settings → Battery → Background usage limits → Never sleeping apps**. |
| Talk does nothing | Allow the microphone for Automata in **Settings → Apps → Automata → Permissions**. |
| "Could not load models" | Check the key, your connection, and that the key's account has credit. |
| The bar is gone | You closed it. Open the Automata app and it returns. |
| It cannot see inside an app | Some apps (banking, some video) hide their screens from screen readers and screenshots. Automata cannot work there. |

## Why not on Google Play

Google Play restricts the Accessibility API to apps built for people with disabilities, and a
general-purpose agent does not qualify. So Automata is distributed here, as a signed APK on the
[Releases](../../releases) page. Every release is signed with the same key, so updates install
over the previous version and keep your settings. To update, download the newer APK and install
it the same way.

## How it works

```
 voice ──> speech to text ─┐
 typed request ────────────┤
                           v
                  helper model: is this a request, a correction, or just talk?
                           v
   screen as a numbered ──> planner model ──> one command per line
   list of elements             ^                    │
   (screenshot on `look`)       │                    v
                                │              safety rules ──> ask you, or go on
                                │                    │
                                │                    v
                                └── wait for the ── executor: tap, type, scroll,
                                    screen to settle   open app, press back/home
```

The planner writes a small command language: `click 12`, `type 4 "hello"`, `scroll - down`,
`open "Clock"`, `press back`, `look`, `ask "…"`, `done "…"`. Element numbers come from the
accessibility tree, so most steps need no screenshot, which keeps them quick and cheap.

| Piece | Where |
|---|---|
| Command language and parser | [`core/Command.kt`](app/src/main/java/com/automata/core/Command.kt) |
| The loop and the planner prompt | [`core/Agent.kt`](app/src/main/java/com/automata/core/Agent.kt) |
| Offline safety rules | [`core/SafetyGate.kt`](app/src/main/java/com/automata/core/SafetyGate.kt) |
| Helper-model questions | [`core/Decider.kt`](app/src/main/java/com/automata/core/Decider.kt) |
| "Stop listening", "pause", "stop" | [`core/SelfCommands.kt`](app/src/main/java/com/automata/core/SelfCommands.kt) |
| Providers and model suggestions | [`llm/Provider.kt`](app/src/main/java/com/automata/llm/Provider.kt) |
| Streaming client (OpenAI and Anthropic formats) | [`llm/LlmClient.kt`](app/src/main/java/com/automata/llm/LlmClient.kt) |
| Accessibility tree to numbered list | [`perception/ScreenTree.kt`](app/src/main/java/com/automata/perception/ScreenTree.kt) |
| Taps, typing, gestures | [`service/Executor.kt`](app/src/main/java/com/automata/service/Executor.kt) |
| The accessibility service | [`service/AutomataAccessibilityService.kt`](app/src/main/java/com/automata/service/AutomataAccessibilityService.kt) |
| Floating bar, note, pointer | [`overlay/`](app/src/main/java/com/automata/overlay) |
| Microphone and speech | [`voice/`](app/src/main/java/com/automata/voice) |
| App screen | [`ui/MainActivity.kt`](app/src/main/java/com/automata/ui/MainActivity.kt) |

Permissions: `INTERNET` (to reach your model), `RECORD_AUDIO` (Talk), and the accessibility
service you switch on yourself. Nothing else.

## Build from source

Needs JDK 17 and Android SDK 35.

```bash
./gradlew testDebugUnitTest assembleDebug
```

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

To follow what the agent hears, decides and does, one event per line:

```bash
adb logcat -s activitylog
```

## Known limits

- Apps that block screen readers or set `FLAG_SECURE` cannot be read.
- Games, maps and other screens drawn as one picture need screenshots every step, which is slower and costs more.
- Speech recognition is as good as your phone's speech service, in the languages it supports.
- Steps take as long as your model takes to answer; a slow model makes a slow agent.
- Aggressive battery savers can put the service to sleep; see [Troubleshooting](#troubleshooting).

## Contributing

Issues and pull requests are welcome. Please run the unit tests before sending one, and say
which phone and Android version you tried it on. Never include an API key in an issue or a log.