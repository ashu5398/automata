package com.automata.llm

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Msg(val role: String, val text: String, val jpeg: ByteArray? = null)

/**
 * Thin HTTP client for the two wire formats the app's providers use: OpenAI Chat Completions
 * (OpenAI, Gemini's compatible surface, Ollama, LM Studio, vLLM) and Anthropic's Messages API
 * for Claude. No vendor SDK; [baseUrl] ends in /v1 (or whatever precedes the route).
 */
class LlmClient(
    baseUrl: String,
    private val apiKey: String,
    /**
     * Ends each request with an assistant turn holding an empty think block, which a Qwen-style
     * model continues from as if it had already finished reasoning. On Ollama's /v1 endpoint the
     * documented switches (think, reasoning_effort) are ignored for these models, and left alone
     * they can reason in circles for a minute without writing a command.
     */
    skipThinking: Boolean = false,
    private val dialect: Dialect = Dialect.OPENAI,
) {
    // Claude rejects a request that ends in an assistant turn, so the prefill is OpenAI-shape only.
    private val skipThinking = skipThinking && dialect == Dialect.OPENAI
    private val claude get() = dialect == Dialect.ANTHROPIC

    private val root = baseUrl.trim().trimEnd('/')
    private val url = if (dialect == Dialect.ANTHROPIC) "$root/messages" else "$root/chat/completions"

    /**
     * Names of the models the server offers, from GET /models, sorted. OpenAI-style servers answer
     * {"data":[{"id":..}]}; a few (Ollama's native route behind a proxy) answer {"models":[{"name":..}]}.
     * Sends the key and nothing else. Throws when the server has no such route or cannot be reached.
     */
    suspend fun models(): List<String> {
        val request = Request.Builder().url(if (claude) "$root/models?limit=100" else "$root/models").get().auth().build()
        return runInterruptible(Dispatchers.IO) {
            cancellable {
                quick.newCall(request).execute().use { resp ->
                    val body = resp.body?.string()
                    if (!resp.isSuccessful) throw IOException(errorText(resp.code, body))
                    val json = JSONObject(body ?: "{}")
                    val list = json.optJSONArray("data") ?: json.optJSONArray("models") ?: JSONArray()
                    (0 until list.length()).mapNotNull { i ->
                        val item = list.optJSONObject(i) ?: return@mapNotNull list.optString(i).ifBlank { null }
                        // Gemini lists "models/gemini-..." and accepts the bare name.
                        item.optString("id").ifBlank { item.optString("name") }.removePrefix("models/").ifBlank { null }
                    }.distinct().sortedBy { it.lowercase() }
                }
            }
        }
    }

    /**
     * Streams a completion, calling [onDelta] with each text fragment on an IO thread. The read is
     * blocking, so it runs inside [runInterruptible]: cancelling the coroutine interrupts the thread
     * and OkHttp aborts the socket, which is how "stop" cuts the model off mid-sentence.
     */
    suspend fun stream(model: String, messages: List<Msg>, onDelta: (String) -> Unit) {
        val request = request(model, messages, stream = true)
        logRequest(model, messages)
        val reply = StringBuilder()
        val thinking = StringBuilder()
        try {
          runInterruptible(Dispatchers.IO) {
          cancellable {
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException(errorText(resp.code, resp.body?.string()))
                val source = resp.body?.source() ?: throw IOException("empty response")
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.substring(5).trim()
                    if (data == "[DONE]") break
                    val event = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    if (claude) {
                        // A safety classifier can end the turn early with HTTP 200. What was
                        // written before that is not an answer and must not be run.
                        if (event.optJSONObject("delta")?.optString("stop_reason") == "refusal") {
                            throw IOException("Claude declined this request.")
                        }
                        if (event.optString("type") == "error") {
                            throw IOException("Model server said: " + event.optJSONObject("error")?.optString("message"))
                        }
                    }
                    val obj = if (claude) event.optJSONObject("delta")?.takeIf { it.optString("type") == "text_delta" }
                    else event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")
                    val delta = obj?.optString(if (claude) "text" else "content", "").orEmpty()
                    // Thinking models stream their reasoning in a separate field. It is logged, never run.
                    if (!claude) thinking.append(obj?.optString("reasoning", "").orEmpty())
                    if (delta.isNotEmpty()) {
                        reply.append(delta)
                        onDelta(delta)
                    }
                }
            }
          }
          }
        } finally {
            // Also when the stream was cut short: what the model had written so far is what ran.
            if (thinking.isNotEmpty()) logLong("~~ thinking\n$thinking")
            logLong("<< $model\n$reply")
        }
    }

    suspend fun complete(model: String, messages: List<Msg>): String {
        val request = request(model, messages, stream = false)
        logRequest(model, messages)
        return runInterruptible(Dispatchers.IO) {
            cancellable {
                http.newCall(request).execute().use { resp ->
                    val body = resp.body?.string()
                    if (!resp.isSuccessful) throw IOException(errorText(resp.code, body))
                    val json = JSONObject(body ?: "{}")
                    if (claude) {
                        if (json.optString("stop_reason") == "refusal") throw IOException("Claude declined this request.")
                        val blocks = json.optJSONArray("content") ?: JSONArray()
                        (0 until blocks.length()).map { blocks.getJSONObject(it) }
                            .filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
                    } else {
                        json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content", "")
                    }
                }
            }
        }.also { logLong("<< $model\n$it") }
    }

    /** Everything sent and received goes to logcat under [TAG]: `adb logcat -s Automata`. Never the key. */
    private fun logRequest(model: String, messages: List<Msg>) {
        // The system prompt is the same every time; log the conversation after it.
        val body = messages.filter { it.role != "system" }.joinToString("\n") { m ->
            "[${m.role}${if (m.jpeg != null) " +image ${m.jpeg.size / 1024}KB" else ""}] ${m.text}"
        }
        logLong(">> $model @ $url\n$body")
    }

    /** logcat cuts a line at about 4000 characters, so long text is written in pieces. */
    private fun logLong(text: String) {
        text.chunked(3500).forEach { Log.d(TAG, it) }
    }

    /**
     * When the coroutine is cancelled, runInterruptible interrupts this thread and okio reports it
     * as InterruptedIOException, which is an IOException and would read as a network failure.
     * Rethrown as InterruptedException it becomes the cancellation it really is. A read timeout
     * is a subclass of the same exception and must stay an error.
     */
    private inline fun <T> cancellable(block: () -> T): T = try {
        block()
    } catch (e: java.io.InterruptedIOException) {
        if (e is java.net.SocketTimeoutException) throw e
        throw InterruptedException(e.message)
    }

    private fun Request.Builder.auth(): Request.Builder {
        if (claude) {
            header("x-api-key", apiKey)
            header("anthropic-version", ANTHROPIC_VERSION)
        } else if (apiKey.isNotBlank()) {
            header("Authorization", "Bearer $apiKey")
        }
        return this
    }

    /**
     * The same conversation in Anthropic's shape: the system prompt is a field of its own, an
     * image is a base64 block that goes before the text about it, and max_tokens is required.
     */
    private fun claudeRequest(model: String, messages: List<Msg>, stream: Boolean): Request {
        val arr = JSONArray()
        for (m in messages.filter { it.role != "system" }) {
            val obj = JSONObject().put("role", m.role)
            if (m.jpeg == null) {
                obj.put("content", m.text)
            } else {
                obj.put(
                    "content",
                    JSONArray()
                        .put(
                            JSONObject().put("type", "image").put(
                                "source",
                                JSONObject().put("type", "base64").put("media_type", "image/jpeg")
                                    .put("data", Base64.encodeToString(m.jpeg, Base64.NO_WRAP)),
                            ),
                        )
                        .put(JSONObject().put("type", "text").put("text", m.text)),
                )
            }
            arr.put(obj)
        }
        val body = JSONObject().put("model", model).put("messages", arr).put("stream", stream)
            // Room for the model's reasoning as well as its few lines of commands. A streamed
            // reply cannot time out on size; a single-shot one stays under the HTTP timeout.
            .put("max_tokens", if (stream) 64000 else 16000)
        messages.filter { it.role == "system" }.joinToString("\n\n") { it.text }.takeIf { it.isNotBlank() }
            ?.let { body.put("system", it) }
        val builder = Request.Builder().url(url).auth()
        // On the models whose safety classifiers can decline a request, let the service retry it
        // on the model it recommends instead of handing back a refusal mid-task.
        if (FALLBACK_MODELS.any { model == it }) {
            body.put("fallbacks", "default")
            builder.header("anthropic-beta", "server-side-fallback-2026-07-01")
        }
        return builder.post(body.toString().toRequestBody("application/json".toMediaType())).build()
    }

    private fun request(model: String, messages: List<Msg>, stream: Boolean): Request {
        if (claude) return claudeRequest(model, messages, stream)
        val arr = JSONArray()
        for (m in messages) {
            val obj = JSONObject().put("role", m.role)
            if (m.jpeg == null) {
                obj.put("content", m.text)
            } else {
                val b64 = Base64.encodeToString(m.jpeg, Base64.NO_WRAP)
                obj.put(
                    "content",
                    JSONArray()
                        .put(JSONObject().put("type", "text").put("text", m.text))
                        .put(
                            JSONObject().put("type", "image_url")
                                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")),
                        ),
                )
            }
            arr.put(obj)
        }
        if (skipThinking) arr.put(JSONObject().put("role", "assistant").put("content", "<think>\n\n</think>\n\n"))
        val body = JSONObject().put("model", model).put("messages", arr).put("stream", stream)
        if (skipThinking) {
            // With its reasoning pre-filled the model sometimes carries on past its answer and
            // writes the next "Results" and screen itself. Cut it off where its own turn ends.
            body.put("stop", JSONArray().put("</think>").put("<think>").put("\nResults:").put("\nScreen elements:"))
        }
        return Request.Builder().url(url).auth()
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    }

    private fun errorText(code: Int, body: String?): String {
        val detail = runCatching { JSONObject(body ?: "").getJSONObject("error").optString("message") }
            .getOrNull().orEmpty().ifBlank { body.orEmpty().take(200) }
        return "Model server said $code: $detail"
    }

    private companion object {
        const val TAG = "Automata"
        const val ANTHROPIC_VERSION = "2026-10-21"
        val FALLBACK_MODELS = setOf(
            "claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5",
        )
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        /** For the model list: a settings screen should not hang a minute on a wrong address. */
        val quick: OkHttpClient = http.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }
}
