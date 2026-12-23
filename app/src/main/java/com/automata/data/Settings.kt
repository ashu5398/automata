package com.automata.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.automata.core.Mode
import com.automata.llm.Provider
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("automata", Context.MODE_PRIVATE)

    /**
     * Which service answers. Each keeps its own key and model choice, so switching between them
     * loses nothing. An install from before providers existed had one free-form server: that
     * becomes [Provider.LOCAL], which still reads the old preference names.
     */
    var provider: Provider
        get() = runCatching { Provider.valueOf(prefs.getString("provider", null) ?: "") }.getOrNull()
            ?: if (prefs.contains("baseUrl") && !prefs.getString("baseUrl", "").orEmpty().contains("api.openai.com")) Provider.LOCAL
            else Provider.OPENAI
        set(v) = prefs.edit().putString("provider", v.name).apply()

    private fun name(key: String, p: Provider) = if (p == Provider.LOCAL) key else "${key}_${p.name}"

    fun baseUrl(p: Provider): String = p.fixedUrl ?: (prefs.getString("baseUrl", "") ?: "")
    fun setLocalUrl(v: String) = prefs.edit().putString("baseUrl", v.trim()).apply()

    fun plannerModel(p: Provider): String = prefs.getString(name("plannerModel", p), null) ?: p.defaultPlanner
    fun setPlannerModel(p: Provider, v: String) = prefs.edit().putString(name("plannerModel", p), v.trim()).apply()

    /** Blank means no decision model: the offline heuristics answer instead. */
    fun deciderModel(p: Provider): String = prefs.getString(name("deciderModel", p), null) ?: p.defaultDecider
    /** The user has set (or emptied) the helper model themselves, so no suggestion should fill it. */
    fun deciderChosen(p: Provider): Boolean = prefs.contains(name("deciderModel", p))
    fun setDeciderModel(p: Provider, v: String) = prefs.edit().putString(name("deciderModel", p), v.trim()).apply()

    /**
     * Stored encrypted under an AES key that lives in the Android Keystore and never leaves it, so
     * the preferences file alone (a backup, a rooted read) does not give up the key.
     */
    fun apiKey(p: Provider): String =
        prefs.getString(name("apiKey", p), null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: ""

    fun setApiKey(p: Provider, v: String) {
        if (v.isBlank()) prefs.edit().remove(name("apiKey", p)).apply()
        else prefs.edit().putString(name("apiKey", p), encrypt(v.trim())).apply()
    }

    // The active provider's values, which is all the agent ever asks for.
    val baseUrl: String get() = baseUrl(provider)
    val plannerModel: String get() = plannerModel(provider)
    val deciderModel: String get() = deciderModel(provider)
    val apiKey: String get() = apiKey(provider)

    /** Enough is filled in for a request to be sent. */
    fun ready(p: Provider = provider): Boolean =
        baseUrl(p).isNotBlank() && plannerModel(p).isNotBlank() && (!p.needsKey || apiKey(p).isNotBlank())

    /**
     * Automata always acts for real. The engine can still do a dry run (it points and touches
     * nothing), which is a developer's tool, so there is no switch for it.
     */
    val mode: Mode get() = Mode.ACT

    /**
     * "Go wild": a question Automata would wait on (send this? delete that?) answers itself with
     * yes after [autoAllowSeconds], unless the user says no first. Off, no answer is a no.
     */
    /**
     * The user closed the floating bar. Kept here, not in memory, because Android restarts and
     * reconnects the service on its own (to save memory, after an update, after a reboot) and a
     * bar the user closed must not come back from that. Only opening the app clears it.
     */
    var barClosed: Boolean
        get() = prefs.getBoolean("barClosed", false)
        set(v) = prefs.edit().putBoolean("barClosed", v).apply()

    var goWild: Boolean
        get() = prefs.getBoolean("goWild", false)
        set(v) = prefs.edit().putBoolean("goWild", v).apply()

    var autoAllowSeconds: Int
        get() = prefs.getInt("autoAllowSeconds", 5).coerceIn(AUTO_ALLOW_MIN, AUTO_ALLOW_MAX)
        set(v) = prefs.edit().putInt("autoAllowSeconds", v.coerceIn(AUTO_ALLOW_MIN, AUTO_ALLOW_MAX)).apply()

    var askDeciderAboutRisk: Boolean
        get() = prefs.getBoolean("askRisk", true)
        set(v) = prefs.edit().putBoolean("askRisk", v).apply()

    /** Unset means decide from the model name: on for Qwen-family models, off otherwise. */
    var skipThinking: Boolean
        get() = if (prefs.contains("skipThinking")) prefs.getBoolean("skipThinking", false)
        else plannerModel.contains("qwen", ignoreCase = true)
        set(v) = prefs.edit().putBoolean("skipThinking", v).apply()

    /**
     * The user has read what is sent and agreed to send it to this provider. Asked per provider:
     * agreeing to a server on your own desk is not agreeing to a company's. Nothing is sent before this.
     */
    fun consented(p: Provider): Boolean = prefs.getBoolean(name("consented", p), false)
    fun setConsented(p: Provider, v: Boolean) = prefs.edit().putBoolean(name("consented", p), v).apply()
    val consented: Boolean get() = consented(provider)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val raw = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV_BYTES))
        return String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES))
    }

    companion object {
        const val AUTO_ALLOW_MIN = 3
        const val AUTO_ALLOW_MAX = 10
        private const val ALIAS = "automata_api_key"
        private const val IV_BYTES = 12
    }
}
