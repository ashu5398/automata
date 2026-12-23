package com.automata.llm

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Runs the client against a stand-in for Anthropic's Messages API and checks both directions. */
class ClaudeDialectTest {
    private val server = MockWebServer()
    private var seen: RecordedRequest? = null
    private var body = JSONObject()
    private var stopReason = "end_turn"

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen = request
                if (request.path.orEmpty().startsWith("/v1/models")) {
                    return MockResponse().setBody("""{"data":[{"id":"claude-opus-5-5"},{"id":"claude-haiku-5-5"}],"has_more":false}""")
                }
                body = JSONObject(request.body.readUtf8())
                val out = if (body.optBoolean("stream")) {
                    listOf(
                        """{"type":"message_start","message":{"id":"msg_1"}}""",
                        """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
                        """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hidden"}}""",
                        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"plan \"x | 3\"\n"}}""",
                        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"click 3"}}""",
                        """{"type":"message_delta","delta":{"stop_reason":"$stopReason"},"usage":{"output_tokens":9}}""",
                        """{"type":"message_stop"}""",
                    ).joinToString("") { "event: x\ndata: $it\n\n" }
                } else {
                    """{"stop_reason":"$stopReason","content":[{"type":"thinking","thinking":""},{"type":"text","text":"{\"risky\":false}"}]}"""
                }
                return MockResponse().setBody(out)
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun client() =
        LlmClient(server.url("/v1").toString(), "k-test", skipThinking = true, dialect = Dialect.ANTHROPIC)

    private val turns = listOf(
        Msg("system", "rules"),
        Msg("user", "Task: x"),
        Msg("assistant", "open \"A\""),
        Msg("user", "Results: ok"),
    )

    @Test fun streamsTextAndSendsClaudeShape() = runBlocking {
        val got = StringBuilder()
        client().stream("claude-opus-5-5", turns) { got.append(it) }
        assertEquals("plan \"x | 3\"\nclick 3", got.toString())
        val h = seen!!
        assertEquals("k-test", h.getHeader("x-api-key"))
        assertEquals("2026-10-21", h.getHeader("anthropic-version"))
        assertNull(h.getHeader("Authorization"))
        assertEquals("server-side-fallback-2026-07-01", h.getHeader("anthropic-beta"))
        assertEquals("default", body.getString("fallbacks"))
        assertEquals("rules", body.getString("system"))
        assertTrue(body.getInt("max_tokens") > 0)
        val msgs = body.getJSONArray("messages")
        // No system turn, and no assistant prefill at the end even with skipThinking asked for.
        assertEquals(
            listOf("user", "assistant", "user"),
            (0 until msgs.length()).map { msgs.getJSONObject(it).getString("role") },
        )
        assertFalse(body.has("stop"))
        assertFalse(body.has("temperature"))
    }

    @Test fun olderModelGetsNoFallbackField() = runBlocking {
        assertEquals("{\"risky\":false}", client().complete("claude-haiku-4-5", turns))
        assertFalse(body.has("fallbacks"))
        assertNull(seen!!.getHeader("anthropic-beta"))
    }

    @Test fun refusalIsAnErrorNotAnAnswer() {
        stopReason = "refusal"
        val streamed = runCatching { runBlocking { client().stream("claude-opus-5-5", turns) {} } }
        val single = runCatching { runBlocking { client().complete("claude-opus-5-5", turns) } }
        assertTrue(streamed.exceptionOrNull()?.message.orEmpty().contains("declined"))
        assertTrue(single.exceptionOrNull()?.message.orEmpty().contains("declined"))
    }

    @Test fun listsModels() = runBlocking {
        assertEquals(listOf("claude-haiku-5-5", "claude-opus-5-5"), client().models())
        assertEquals("k-test", seen!!.getHeader("x-api-key"))
    }
}
