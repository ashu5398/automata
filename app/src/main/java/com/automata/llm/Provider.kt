package com.automata.llm

/** How a server expects to be spoken to. */
enum class Dialect { OPENAI, ANTHROPIC }

/**
 * The four places a model can come from. Three are hosted services with a fixed address, so all
 * they need from the user is a key; the fourth is any server that speaks OpenAI Chat Completions
 * (OpenRouter, Ollama, LM Studio, vLLM, a company gateway), which needs its address and, when hosted, a key.
 */
enum class Provider(
    val label: String,
    val host: String,
    val fixedUrl: String?,
    val dialect: Dialect,
    val needsKey: Boolean,
    val keyHint: String,
    val defaultPlanner: String = "",
    val defaultDecider: String = "",
    /** The model to offer for the main job, and for the small quick questions. None for a server of the user's own. */
    val suggestedPlanner: Suggestion? = null,
    val suggestedDecider: Suggestion? = null,
) {
    OPENAI(
        label = "ChatGPT",
        host = "api.openai.com",
        fixedUrl = "https://api.openai.com/v1",
        dialect = Dialect.OPENAI,
        needsKey = true,
        keyHint = "OpenAI API key (Get one at platform.openai.com)",
        suggestedPlanner = Suggestion("GPT-6.1 Terra", "quick, and reads the screen well", listOf("gpt-6.1-terra", "terra")),
        suggestedDecider = Suggestion("GPT-6 Luna", "the smallest and quickest", listOf("gpt-6-luna", "luna")),
    ),
    CLAUDE(
        label = "Claude",
        host = "api.anthropic.com",
        fixedUrl = "https://api.anthropic.com/v1",
        dialect = Dialect.ANTHROPIC,
        needsKey = true,
        keyHint = "Anthropic API key (Get one at platform.claude.com)",
        defaultPlanner = "claude-opus-5-5",
        defaultDecider = "claude-haiku-5-5",
        suggestedPlanner = Suggestion("Claude Opus 5.5", "pick Sonnet 5.5 for quicker steps", listOf("claude-opus-5-5", "opus")),
        suggestedDecider = Suggestion("Claude Haiku 5.5", "the smallest and quickest", listOf("claude-haiku-5-5", "haiku")),
    ),
    GEMINI(
        label = "Gemini",
        host = "generativelanguage.googleapis.com",
        // Google's OpenAI-compatible surface: same requests as ChatGPT, different address.
        fixedUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        dialect = Dialect.OPENAI,
        needsKey = true,
        keyHint = "Gemini API key (Get one at aistudio.google.com)",
        // Google renames its Flash models often, so these go by family, newest version first.
        suggestedPlanner = Suggestion("the newest Gemini Flash", "quick, and reads the screen well", listOf("flash"), avoid = listOf("lite")),
        suggestedDecider = Suggestion("the newest Gemini Flash-Lite", "the smallest and quickest", listOf("flash-lite")),
    ),
    // Shown as "Custom Routers". The constant keeps its old name because the saved choice is stored by it.
    LOCAL(
        label = "Custom Routers",
        host = "",
        fixedUrl = null,
        dialect = Dialect.OPENAI,
        needsKey = false,
        keyHint = "API key (Needed for OpenRouter and other hosted routers; leave empty for your own server)",
    ),
}

/**
 * A model worth offering by default. Named for people in [name]; found in a server's own list by
 * [wanted], most exact first, because what an account really has is only known once it is asked
 * (ids gain date suffixes, families get renamed, older accounts keep older models).
 */
class Suggestion(
    val name: String,
    val why: String,
    private val wanted: List<String>,
    private val avoid: List<String> = emptyList(),
) {
    /** The id in [models] this suggestion means, or null if the server offers nothing like it. */
    fun pick(models: List<String>): String? {
        // Variants of a chat model that are not for chatting.
        val usable = models.filter { id ->
            val low = id.lowercase()
            (avoid + NOT_CHAT).none { it in low }
        }
        for (want in wanted) {
            usable.firstOrNull { it.equals(want, ignoreCase = true) }?.let { return it }
            // Newest version of the family first; among equals the plain id beats a dated one.
            usable.filter { want in it.lowercase() }
                .sortedWith(compareByDescending<String> { version(it) }.thenBy { it.length })
                .firstOrNull()?.let { return it }
        }
        return null
    }

    private fun version(id: String): Double =
        Regex("(\\d+(?:\\.\\d+)?)").find(id)?.value?.toDoubleOrNull() ?: 0.0

    private companion object {
        val NOT_CHAT = listOf("image", "tts", "audio", "live", "embed", "realtime", "transcribe", "search", "vision-only")
    }
}
