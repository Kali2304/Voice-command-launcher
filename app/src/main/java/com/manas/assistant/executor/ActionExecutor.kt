package com.manas.assistant.executor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.manas.assistant.data.*

private val appAliases = mapOf(
    "chrome"   to "com.android.chrome",
    "browser"  to "com.android.chrome",
    "grown"    to "com.android.chrome",   // ← Vosk mishears "chrome" as this
    "gloom"    to "com.android.chrome",   // ← and this
    "groom"    to "com.android.chrome",   // ← likely variation

    "youtube"  to "com.google.android.youtube",
    "you tube" to "com.google.android.youtube",

    "whatsapp"  to "com.whatsapp",
    "whats app" to "com.whatsapp",

    "spotify"  to "com.spotify.music",
    "brave"    to "com.brave.browser"
)

object ActionExecutor {

    // ✅ FIX: lastCommand removed entirely
    // Deduplication now handled by VoskManager's 2-second reset window
    // Keeping it here caused "open chrome" to only work once per app session

    fun execute(context: Context, intentData: IntentData) {
        when (intentData.action) {
            ActionType.OPEN_APP   -> intentData.appName?.let { openApp(context, it) }
            ActionType.PLAY_MUSIC -> intentData.query?.let { playMusic(context, it, intentData.appName) }
            else -> Log.w("ActionExecutor", "Action not yet implemented: ${intentData.action}")
        }
    }

    // ─────────────────────────────────────────────────────────
    // OPEN APP
    // ─────────────────────────────────────────────────────────

    private fun openApp(context: Context, appName: String) {
        val pm = context.packageManager
        val cleaned = appName.lowercase().trim()
        val normalized = cleaned.replace(" ", "")

        // 1. Try alias map first (fastest, most reliable)
        val aliasPackage = appAliases[cleaned] ?: appAliases[normalized]
        if (aliasPackage != null) {
            val intent = pm.getLaunchIntentForPackage(aliasPackage)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Log.d("ActionExecutor", "Opened via alias: $aliasPackage")
                return
            } else {
                Log.w("ActionExecutor", "Alias found but app not installed: $aliasPackage")
            }
        }

        // 2. Fallback: search installed apps by label
        val launcherIntent = Intent(Intent.ACTION_MAIN, null)
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcherIntent, 0)

        val matchedApp = apps.find {
            val label = it.loadLabel(pm).toString().lowercase().replace(" ", "")
            val packageName = it.activityInfo.packageName.lowercase()
            label == normalized || packageName.contains(normalized)
        }

        if (matchedApp != null) {
            val launchIntent = pm.getLaunchIntentForPackage(matchedApp.activityInfo.packageName)
            launchIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            Log.d("ActionExecutor", "Opened via label match: ${matchedApp.activityInfo.packageName}")
        } else {
            Log.e("ActionExecutor", "App not found: $appName (normalized: $normalized)")
        }
    }

    // ─────────────────────────────────────────────────────────
    // PLAY MUSIC
    // ─────────────────────────────────────────────────────────

    private fun playMusic(context: Context, query: String, appName: String?) {
        val targetApp = appName ?: getDefaultMusicApp(context)
        // "believer by imagine dragons" → "believer imagine dragons"
        val formattedQuery = query.trim().replace(" by ", " ")

        when (targetApp) {
            "spotify" -> {
                try {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        data = Uri.parse("spotify:search:$formattedQuery")
                        setPackage("com.spotify.music")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    Log.e("ActionExecutor", "Spotify failed, falling back to YouTube: ${e.message}")
                    openYoutubeSearch(context, formattedQuery)
                }
            }
            "youtube" -> openYoutubeSearch(context, formattedQuery)
            "chrome", "browser", "brave" -> openYoutubeSearch(context, formattedQuery)
            else -> {
                Log.w("ActionExecutor", "Unknown music app '$targetApp', falling back to YouTube")
                openYoutubeSearch(context, formattedQuery)
            }
        }
    }

    private fun getDefaultMusicApp(context: Context): String {
        val pm = context.packageManager
        return when {
            pm.getLaunchIntentForPackage("com.spotify.music") != null -> "spotify"
            pm.getLaunchIntentForPackage("com.google.android.youtube") != null -> "youtube"
            else -> "browser"
        }
    }

    private fun openYoutubeSearch(context: Context, query: String) {
        val encoded = Uri.encode(query)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}