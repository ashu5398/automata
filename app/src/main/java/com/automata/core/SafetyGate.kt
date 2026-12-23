package com.automata.core

enum class Verdict { ALLOW, CONFIRM, BLOCK }

data class GateResult(val verdict: Verdict, val reason: String = "")

/** What a command is about to touch, as far as the accessibility tree can tell. */
data class Target(
    val label: String,
    val packageName: String,
    val isPassword: Boolean = false,
    /** A switch, checkbox or radio button: touching it changes a setting. */
    val toggles: Boolean = false,
)

/**
 * Offline rules that hold whatever any model says. A decision model may add confirmations on top
 * of this floor; it can never remove one.
 */
object SafetyGate {

    private val risky = Regex(
        "\\b(send|pay|buy|purchase|order|checkout|check out|delete|remove|uninstall|transfer|" +
            "confirm|submit|post|publish|share|sign out|log out|logout|erase|reset|donate|" +
            "subscribe|install|accept|agree|allow|grant|call|book|withdraw|deposit|forget|clear|" +
            "wipe|discard|disconnect|unpair|revoke|disable|deactivate|turn off|turn on|enable|" +
            "factory|restore|block|report|archive|leave|unlink|cancel subscription)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** System surfaces where the user's own decision is the point; the agent must not answer for them. */
    private val consentPackages = setOf(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    fun check(cmd: Command, target: Target?, ownPackage: String): GateResult {
        if (!cmd.acts) return GateResult(Verdict.ALLOW)

        if (target != null) {
            if (target.packageName == ownPackage) {
                return GateResult(Verdict.BLOCK, "Automata does not operate its own controls")
            }
            if (target.packageName in consentPackages) {
                return GateResult(Verdict.BLOCK, "permission and install prompts are yours to answer")
            }
            if (target.isPassword && cmd is Command.Type) {
                return GateResult(Verdict.BLOCK, "password fields are yours to fill in")
            }
        }

        val touches = cmd is Command.Click || cmd is Command.LongClick || cmd is Command.Tap
        // In system settings a toggle is the action itself (Wi-Fi, location, a security option),
        // and its label rarely says so. The user decides each one.
        if (touches && target != null && target.toggles && target.packageName.contains("settings")) {
            return GateResult(Verdict.CONFIRM, "this changes a system setting")
        }
        if (touches && target != null && risky.containsMatchIn(target.label)) {
            return GateResult(Verdict.CONFIRM, "\"${target.label.take(40)}\" looks like it sends, pays or deletes")
        }
        return GateResult(Verdict.ALLOW)
    }

    /** Commands worth a second opinion from the decision model when the offline rules allowed them. */
    fun worthAsking(cmd: Command): Boolean =
        cmd is Command.Click || cmd is Command.LongClick || cmd is Command.Tap ||
            (cmd is Command.Press && cmd.key == Key.ENTER)
}
