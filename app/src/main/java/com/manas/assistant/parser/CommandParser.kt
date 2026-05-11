package com.manas.assistant.parser

import com.manas.assistant.data.*

object CommandParser {

    private val playTriggers = listOf(
        "play", "put on", "listen to", "listen"
        // ✅ Removed "start" — too ambiguous, conflicts with "start app" open trigger
    )

    private val openTriggers = listOf(
        "open", "launch", "start app", "start"
        // ✅ "start" moved here — "start chrome" should open, not play music
    )

    private val noiseWords = listOf(
        "please", "can you", "could you", "hey", "assistant"
    )

    fun parse(text: String): IntentData {

        var lower = text.lowercase()

        // Remove noise words
        noiseWords.forEach {
            lower = lower.replace(it, "")
        }
        lower = lower.trim()

        return when {

            // ─── PLAY MUSIC (checked first — more specific triggers) ───
            playTriggers.any { lower.contains(it) } -> {

                var query = lower
                var app: String? = null

                // Detect explicit platform
                when {
                    query.contains("on spotify") -> {
                        app = "spotify"
                        query = query.replace("on spotify", "")
                    }
                    query.contains("on youtube") -> {
                        app = "youtube"
                        query = query.replace("on youtube", "")
                    }
                    query.contains("on chrome") -> {
                        app = "chrome"
                        query = query.replace("on chrome", "")
                    }
                    query.contains("on brave") -> {
                        app = "brave"
                        query = query.replace("on brave", "")
                    }
                }

                // Remove trigger word from wherever it appears
                // ✅ FIX: use contains() not startsWith() — natural phrasing
                // puts trigger anywhere ("i want to play believer")
                playTriggers.forEach { trigger ->
                    query = query.replace(trigger, "")
                }

                // Clean filler connectors but keep "by" (artist separator)
                query = query
                    .replace(" on ", " ")
                    .replace(" in ", " ")
                    .replace(" using ", " ")
                    .trim()

                IntentData(
                    action = ActionType.PLAY_MUSIC,
                    appName = app,
                    query = query.ifBlank { null }
                )
            }

            // ─── OPEN APP ───
            openTriggers.any { lower.contains(it) } -> {

                var app = lower

                // Remove trigger word
                openTriggers.forEach { trigger ->
                    app = app.replace(trigger, "")
                }

                app = app.trim()

                IntentData(
                    action = ActionType.OPEN_APP,
                    appName = app.ifBlank { null }
                )
            }

            // ─── NO MATCH ───
            else -> IntentData(action = ActionType.UNKNOWN)
        }
    }
}