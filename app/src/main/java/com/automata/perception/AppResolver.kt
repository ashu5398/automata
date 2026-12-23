package com.automata.perception

import android.content.Context
import android.content.Intent

/** Finds an installed, launchable app by the name the user would say. */
class AppResolver(private val context: Context) {

    private data class App(val label: String, val packageName: String)

    private fun apps(): List<App> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0).map {
            App(it.loadLabel(pm).toString(), it.activityInfo.packageName)
        }
    }

    fun resolve(name: String): String? {
        val q = name.trim().lowercase()
        if (q.isEmpty()) return null
        val all = apps()
        // Models often name the package instead of the label.
        all.firstOrNull { it.packageName.equals(q, ignoreCase = true) }?.let { return it.packageName }
        // Exact beats prefix beats substring; among equals the shortest label is the closest match.
        return (
            all.filter { it.label.lowercase() == q }.ifEmpty {
                all.filter { it.label.lowercase().startsWith(q) }.ifEmpty {
                    all.filter { it.label.lowercase().contains(q) }
                }
            }
            ).minByOrNull { it.label.length }?.packageName
    }

    /** The names of the installed apps, as the user would say them. */
    fun labels(): List<String> = apps().map { it.label }.distinct()

    /**
     * The installed apps whose names are nearest to [name] in spelling. Speech recognition
     * writes an unusual app name as the nearest ordinary word ("Botium" for "Botim"); this is
     * what lets the planner see what was probably meant.
     */
    fun closest(name: String, count: Int = 3): List<String> {
        val q = name.trim().lowercase()
        return labels().map { it to distance(q, it.lowercase()) }
            .filter { (label, d) -> d <= maxOf(2, maxOf(q.length, label.length) / 2) }
            .sortedBy { it.second }.take(count).map { it.first }
    }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    fun launch(name: String): Boolean {
        val pkg = resolve(name) ?: return false
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
