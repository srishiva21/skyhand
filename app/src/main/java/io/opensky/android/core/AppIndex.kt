package io.opensky.android.core

import android.content.Context
import android.content.Intent

/**
 * Ranked launcher app index (<0.2ms lookup).
 * Fixes v0.4.0's arbitrary substring matching by ranking:
 * exact label > startsWith label > word boundary > label contains > exact pkg segment > pkg contains.
 */
data class IndexedApp(
    val displayLabel: String,
    val lowerLabel: String,
    val packageName: String,
    val lowerPkg: String,
    val pkgSegments: List<String>
)

class AppIndex(initialApps: List<IndexedApp> = emptyList()) {
    @Volatile
    private var exactMap: Map<String, IndexedApp> = emptyMap()

    @Volatile
    private var allApps: List<IndexedApp> = emptyList()

    init {
        if (initialApps.isNotEmpty()) updateApps(initialApps)
    }

    fun updateApps(apps: List<IndexedApp>) {
        val exact = HashMap<String, IndexedApp>(apps.size)
        for (a in apps) {
            exact.putIfAbsent(a.lowerLabel, a)
        }
        exactMap = exact
        allApps = apps
    }

    fun refreshFromSystem(context: Context) {
        try {
            val pm = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(launcher, 0)
            val list = ArrayList<IndexedApp>(resolved.size)
            for (ri in resolved) {
                val label = ri.loadLabel(pm).toString().trim()
                val pkg = ri.activityInfo.packageName
                val lowerPkg = pkg.lowercase()
                list.add(
                    IndexedApp(
                        displayLabel = label,
                        lowerLabel = label.lowercase(),
                        packageName = pkg,
                        lowerPkg = lowerPkg,
                        pkgSegments = lowerPkg.split('.')
                    )
                )
            }
            // Prefer shorter canonical labels first when ties happen
            list.sortBy { it.lowerLabel.length }
            updateApps(list)
        } catch (_: Exception) {
        }
    }

    fun resolve(query: String): IndexedApp? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        exactMap[q]?.let { return it }

        val apps = allApps
        if (apps.isEmpty()) return null

        // Built-in friendly aliases for Android categories
        val expandedQueries = when (q) {
            "browser" -> listOf("chrome", "firefox", "brave", "edge", "samsung internet", "browser")
            "files" -> listOf("files", "my files", "file manager")
            "mail" -> listOf("gmail", "outlook", "mail")
            "music" -> listOf("spotify", "youtube music", "music")
            "notes" -> listOf("keep notes", "samsung notes", "notes")
            else -> listOf(q)
        }

        for (candidate in expandedQueries) {
            exactMap[candidate]?.let { return it }
            var best: IndexedApp? = null
            var bestScore = Int.MIN_VALUE

            for (app in apps) {
                val score = scoreMatch(app, candidate)
                if (score > bestScore) {
                    bestScore = score
                    best = app
                }
            }
            if (best != null && bestScore > 0) return best
        }
        return null
    }

    private fun scoreMatch(app: IndexedApp, q: String): Int {
        if (app.lowerLabel == q) return 1000
        if (app.lowerLabel.startsWith("$q ")) return 850 - app.lowerLabel.length
        if (app.lowerLabel.startsWith(q)) return 750 - app.lowerLabel.length
        val words = app.lowerLabel.split(' ', '-', '_')
        if (q in words) return 650 - app.lowerLabel.length
        if (q.length >= 3 && app.lowerLabel.contains(q)) return 450 - app.lowerLabel.length
        if (q in app.pkgSegments) return 350 - app.lowerPkg.length
        if (q.length >= 4 && app.lowerPkg.contains(q)) return 150 - app.lowerPkg.length
        return 0
    }

    fun hasApp(query: String): Boolean = resolve(query) != null
}
