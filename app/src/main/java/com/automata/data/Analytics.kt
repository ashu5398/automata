package com.automata.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings.Secure
import com.automata.BuildConfig
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Anonymous usage counts, sent to PostHog.
 *
 * Off unless the build carries a PostHog key, which only the project's own release builds do:
 * a build from source has an empty key and this object does nothing at all, not even make an id.
 *
 * Everything that can be sent is listed in this file. It is counts and settings, never content:
 * no request text, nothing from the screen, no keys, no server addresses, no error messages.
 */
object Analytics {
    private const val PREFS = "automata_analytics"
    private val json = "application/json".toMediaType()

    private val http by lazy {
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    }
    private var prefs: SharedPreferences? = null
    private var userId = ""
    private var deviceId = ""

    /** The build can report at all. The switch in the app is shown only when this is true. */
    val available: Boolean get() = BuildConfig.POSTHOG_KEY.isNotBlank()

    /** The user's own choice, on until they turn it off. */
    var allowed: Boolean
        get() = prefs?.getBoolean("allowed", true) ?: true
        set(v) { prefs?.edit()?.putBoolean("allowed", v)?.apply() }

    /** Safe to call from every entry point; only the first call does anything. */
    @SuppressLint("HardwareIds")
    fun init(context: Context) {
        if (!available || prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        // A hash of the id Android gives this app on this device. It survives a reinstall, so
        // one phone reinstalling is not counted as many users. The raw id never leaves the phone.
        val androidId = Secure.getString(context.contentResolver, Secure.ANDROID_ID).orEmpty()
        deviceId = if (androidId.isBlank()) "" else sha256("automata:$androidId").take(32)
        val known = p.getString("userId", null)
        userId = known ?: UUID.randomUUID().toString().also { p.edit().putString("userId", it).apply() }
        if (known == null) send("first_session")
    }

    fun appOpened() = send("app_opened")

    fun overlayClosed() = send("overlay_closed")

    /** [source] is "mic" or "text". The request's words are not sent. */
    fun requestStarted(requestId: String, source: String, goWild: Boolean) =
        send("request_started", mapOf("request_id" to requestId, "source" to source, "go_wild" to goWild))

    fun requestCompleted(requestId: String) = send("request_completed", mapOf("request_id" to requestId))

    fun requestStoppedByUser(requestId: String) = send("request_stopped_by_user", mapOf("request_id" to requestId))

    /** Only the fact that it failed. The message can quote the screen, so it stays on the phone. */
    fun requestFailed(requestId: String) = send("request_failed", mapOf("request_id" to requestId))

    fun requestPaused(requestId: String) = send("request_paused", mapOf("request_id" to requestId))

    fun requestResumed(requestId: String) = send("request_resumed", mapOf("request_id" to requestId))

    /** Names only. Sent once per change, not on every keystroke or reopen. */
    fun modelSelected(provider: String, model: String) {
        val p = prefs ?: return
        if (model.isBlank()) return
        val now = "$provider/$model"
        if (p.getString("lastModel", null) == now) return
        p.edit().putString("lastModel", now).apply()
        send("model_selected", mapOf("provider" to provider, "model" to model))
    }

    private fun send(event: String, props: Map<String, Any> = emptyMap()) {
        if (!available || prefs == null || !allowed) return
        val body = payload(BuildConfig.POSTHOG_KEY, event, userId, deviceId, BuildConfig.VERSION_NAME, Instant.now().toString(), props)
        val request = Request.Builder()
            .url(BuildConfig.POSTHOG_HOST.trimEnd('/') + "/i/v0/e/")
            .post(body.toString().toRequestBody(json))
            .build()
        // Best effort: an event that cannot be delivered is dropped, never stored or retried.
        http.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    /** The whole of what one event carries. */
    internal fun payload(
        key: String,
        event: String,
        userId: String,
        deviceId: String,
        version: String,
        time: String,
        props: Map<String, Any>,
    ): JSONObject = JSONObject()
        .put("api_key", key)
        .put("event", event)
        .put("distinct_id", userId)
        .put("timestamp", time)
        .put(
            "properties",
            JSONObject()
                .put("\$lib", "automata-android")
                .put("app_version", version)
                .put("device_id", deviceId)
                .apply { props.forEach { (k, v) -> put(k, v) } },
        )

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
