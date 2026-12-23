package com.automata.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CoreTest {

    @Test fun parsesCommands() {
        assertEquals(Command.Click(12), CommandParser.parse("click 12"))
        assertEquals(Command.Click(3), CommandParser.parse("- `click 3`"))
        assertEquals(Command.Click(3), CommandParser.parse("click [3]"))
        assertEquals(Command.Type(4, "hi"), CommandParser.parse("type [4] \"hi\""))
        assertEquals(Command.Type(4, "hello world"), CommandParser.parse("type 4 \"hello world\""))
        assertEquals(Command.Type(null, "say \"hi\""), CommandParser.parse("type \"say \\\"hi\\\"\""))
        assertEquals(Command.Type(null, "42"), CommandParser.parse("type \"42\""))
        assertEquals(Command.Scroll(null, Direction.DOWN), CommandParser.parse("scroll down"))
        assertEquals(Command.Scroll(null, Direction.UP), CommandParser.parse("scroll - up"))
        assertEquals(Command.Scroll(7, Direction.LEFT), CommandParser.parse("scroll 7 left"))
        assertEquals(Command.Tap(500, 250), CommandParser.parse("tap 500 250"))
        assertEquals(Command.Press(Key.BACK), CommandParser.parse("press back"))
        assertEquals(Command.Open("Google Maps"), CommandParser.parse("open \"Google Maps\""))
        assertEquals(Command.Look, CommandParser.parse("look"))
        assertEquals(Command.Done("found it"), CommandParser.parse("done \"found it\""))
    }

    @Test fun rejectsChatterAndBadArguments() {
        assertNull(CommandParser.parse("Sure, I will click the button."))
        assertNull(CommandParser.parse("click the search button"))
        assertNull(CommandParser.parse("tap 5000 20"))
        assertNull(CommandParser.parse("look at the screen"))
        assertNull(CommandParser.parse(""))
    }

    @Test fun describeRoundTrips() {
        val cmds = listOf(
            Command.Click(1), Command.Type(2, "a b"), Command.Type(null, "x"),
            Command.Scroll(null, Direction.DOWN), Command.Swipe(1, 2, 3, 4), Command.Press(Key.ENTER),
            Command.Open("Maps"), Command.Look, Command.Say("hi"), Command.Done("ok"),
        )
        for (c in cmds) assertEquals(c, CommandParser.parse(c.describe()))
    }

    @Test fun splitsStreamedLines() {
        val s = LineSplitter()
        assertEquals(emptyList<String>(), s.feed("cli"))
        assertEquals(listOf("click 1"), s.feed("ck 1\ntype \"a"))
        assertEquals(listOf("type \"a\""), s.feed("\"\n"))
        assertNull(s.flush())
        s.feed("done")
        assertEquals("done", s.flush())
    }

    @Test fun instantCommands() {
        val apps = { name: String -> name == "maps" }
        assertEquals(listOf(Command.Scroll(null, Direction.DOWN)), InstantCommands.parse("Scroll down.", apps))
        assertEquals(listOf(Command.Press(Key.BACK)), InstantCommands.parse("go back", apps))
        assertEquals(listOf(Command.Open("maps")), InstantCommands.parse("Open Maps", apps))
        assertEquals(listOf(Command.Type(null, "Hello Sam")), InstantCommands.parse("type Hello Sam", apps))
        assertNull(InstantCommands.parse("open the second email", apps))
        assertNull(InstantCommands.parse("scroll down until you see pricing", apps))
    }

    @Test fun safetyGate() {
        val own = "com.automata"
        fun verdict(cmd: Command, t: Target?) = SafetyGate.check(cmd, t, own).verdict
        assertEquals(Verdict.ALLOW, verdict(Command.Click(1), Target("Search", "com.app")))
        assertEquals(Verdict.CONFIRM, verdict(Command.Click(1), Target("Send", "com.app")))
        assertEquals(Verdict.CONFIRM, verdict(Command.Tap(1, 1), Target("Pay AED 20", "com.app")))
        assertEquals(Verdict.ALLOW, verdict(Command.Click(1), Target("Sender name", "com.app")))
        assertEquals(Verdict.BLOCK, verdict(Command.Type(1, "x"), Target("Password", "com.app", isPassword = true)))
        assertEquals(Verdict.BLOCK, verdict(Command.Click(1), Target("Stop", own)))
        assertEquals(
            Verdict.BLOCK,
            verdict(Command.Click(1), Target("While using the app", "com.android.permissioncontroller")),
        )
        assertEquals(Verdict.ALLOW, verdict(Command.Say("Send"), null))
        assertEquals(Verdict.CONFIRM, verdict(Command.Click(1), Target("Forget", "com.android.settings")))
        assertEquals(Verdict.CONFIRM, verdict(Command.Click(1), Target("", "com.android.settings", toggles = true)))
        assertEquals(Verdict.ALLOW, verdict(Command.Click(1), Target("Dark mode", "com.app", toggles = true)))
    }

    @Test fun perceptionHeuristics() {
        val rich = TreeStats(total = 80, labeled = 30, interactive = 12)
        val empty = TreeStats(total = 3, labeled = 0, interactive = 0)
        assertEquals(Perception.TREE, Heuristics.perception("open settings and turn on wifi", rich))
        assertEquals(Perception.BOTH, Heuristics.perception("what animal is visible on the screen", rich))
        assertEquals(Perception.BOTH, Heuristics.perception("tap the play button", empty))
    }

    @Test
    fun planLine() {
        assertEquals(Command.Plan("Battery", 6), CommandParser.parse("plan \"Battery | 6\""))
        assertEquals(Command.Plan("battery usage", null), CommandParser.parse("plan \"battery usage | NONE\""))
        assertEquals(Command.Plan("Battery", 6), CommandParser.parse("plan \"Battery | [6]\""))
        val p = Command.Plan("x", null)
        assertEquals(p, CommandParser.parse(p.describe()))
        assertEquals(false, p.acts)
    }

    @Test
    fun planGuard() {
        assertEquals(true, Heuristics.related("Battery usage details", "Battery"))
        assertEquals(false, Heuristics.related("battery usage open settings and show battery usage", "Developer options"))
        assertEquals(false, Heuristics.related("battery usage", "Bluetooth HCI snoop log filtering"))
        assertEquals(true, Heuristics.related("battery", "Device care · Battery · Storage"))
        assertEquals(true, Heuristics.related("anything", ""))
    }

    @Test
    fun listCommand() {
        assertEquals(Command.ListOnly, CommandParser.parse("list"))
        assertEquals(Command.Look, CommandParser.parse("look"))
        assertEquals(false, Command.ListOnly.acts)
        assertEquals(null, CommandParser.parse("list of things on screen"))
    }

    @Test
    fun narratesStepsInWords() {
        assertEquals("Clicking Submit", Command.Click(13).narrate("Submit"))
        assertEquals("Clicking item 13", Command.Click(13).narrate(""))
        assertEquals("Clicking item 13", Command.Click(13).narrate("Button"))
        assertEquals("Clicking item 13", Command.Click(13).narrate(null))
        assertEquals("Typing \"hello\" into Search", Command.Type(4, "hello").narrate("Search"))
        assertEquals("Typing \"hello\"", Command.Type(null, "hello").narrate(null))
        assertEquals("Scrolling down", Command.Scroll(null, Direction.DOWN).narrate())
        assertEquals("Going back", Command.Press(Key.BACK).narrate())
        assertEquals("Opening Gallery", Command.Open("Gallery").narrate())
        assertEquals("Tapping the screen", Command.Tap(500, 500).narrate(""))
        assertEquals("Clicking Move to\nRecycle bin".replace("\n", " "), Command.Click(3).narrate("Move to\n  Recycle bin"))
        assertEquals(40, Command.Click(1).narrate("x".repeat(90)).removePrefix("Clicking ").length)
    }

    @Test
    fun askCommand() {
        assertEquals(Command.Ask("Which one, Featured or Gallery?"), CommandParser.parse("ask \"Which one, Featured or Gallery?\""))
        assertEquals(false, Command.Ask("x").acts)
        assertNull(CommandParser.parse("ask"))
    }

    @Test
    fun selfCommands() {
        fun idle(t: String) = SelfCommands.parse(t, busy = false, paused = false)
        fun busy(t: String) = SelfCommands.parse(t, busy = true, paused = false)
        fun paused(t: String) = SelfCommands.parse(t, busy = true, paused = true)
        for (t in listOf(
            "stop listening", "Stop listening.", "please stop listening to me", "you can stop listening now",
            "turn off the mic", "turn off mic", "turn the microphone off", "switch off your mic", "mic off",
            "mute yourself", "mute the mic", "don't listen", "go to sleep", "that's all",
        )) {
            assertEquals(t, Control.MIC_OFF, idle(t))
            assertEquals(t, Control.MIC_OFF, busy(t))
        }
        // Things for the phone, not for Automata.
        for (t in listOf("turn off wifi", "stop the music", "mute the video", "turn off the flashlight", "open settings", "stop")) {
            assertNull(t, idle(t))
        }
        assertEquals(Control.STOP, busy("stop"))
        assertEquals(Control.STOP, busy("never mind"))
        assertEquals(Control.PAUSE, busy("pause"))
        assertEquals(Control.PAUSE, busy("hold on"))
        assertNull(busy("continue"))
        assertEquals(Control.RESUME, paused("continue"))
        assertEquals(Control.RESUME, paused("go on"))
        assertEquals(Control.STOP, paused("stop"))
        assertNull(busy("stop the music"))
        assertNull(busy("not this one"))
    }

    @Test
    fun suggestionsPickFromWhatTheServerHas() {
        val openai = listOf("gpt-6-luna", "gpt-6.1-terra", "gpt-6.1-terra-2026-10-01", "gpt-6.2-sol", "gpt-images-2.5", "text-embedding-4")
        assertEquals("gpt-6.1-terra", com.automata.llm.Provider.OPENAI.suggestedPlanner!!.pick(openai))
        assertEquals("gpt-6-luna", com.automata.llm.Provider.OPENAI.suggestedDecider!!.pick(openai))
        // Only a dated id on offer: still the right family.
        assertEquals("gpt-6.1-terra-2026-10-01", com.automata.llm.Provider.OPENAI.suggestedPlanner!!.pick(openai - "gpt-6.1-terra"))
        assertNull(com.automata.llm.Provider.OPENAI.suggestedPlanner!!.pick(listOf("gpt-6.2-sol")))

        val gemini = listOf("gemini-3.1-pro-preview", "gemini-3.5-flash", "gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.8-flash-image", "gemini-3.8-flash-live")
        assertEquals("gemini-3.8-flash", com.automata.llm.Provider.GEMINI.suggestedPlanner!!.pick(gemini))
        assertEquals("gemini-3.5-flash-lite", com.automata.llm.Provider.GEMINI.suggestedDecider!!.pick(gemini))

        val claude = listOf("claude-haiku-4-5", "claude-haiku-5-5", "claude-opus-5-5", "claude-sonnet-5-5", "claude-opus-5")
        assertEquals("claude-opus-5-5", com.automata.llm.Provider.CLAUDE.suggestedPlanner!!.pick(claude))
        assertEquals("claude-haiku-5-5", com.automata.llm.Provider.CLAUDE.suggestedDecider!!.pick(claude))
        assertNull(com.automata.llm.Provider.LOCAL.suggestedPlanner)
    }

    @Test
    fun notesAreCommandsThatTouchNothing() {
        val note = CommandParser.parse("note \"Tomorrow: sunny, 22, no rain\"")
        assertEquals(Command.Note("Tomorrow: sunny, 22, no rain"), note)
        assertFalse(note!!.acts)
        assertNull(CommandParser.parse("note"))
    }

    @Test
    fun usageEventCarriesOnlyWhatIsListed() {
        val body = com.automata.data.Analytics.payload(
            "phc_x", "request_started", "user-1", "dev-1", "0.1.0", "2026-01-01T00:00:00Z",
            mapOf("request_id" to "r1", "source" to "mic", "go_wild" to false),
        )
        assertEquals(setOf("api_key", "event", "distinct_id", "timestamp", "properties"), body.keys().asSequence().toSet())
        assertEquals("user-1", body.getString("distinct_id"))
        assertEquals(
            setOf("\$lib", "app_version", "device_id", "request_id", "source", "go_wild"),
            body.getJSONObject("properties").keys().asSequence().toSet(),
        )
    }
}
