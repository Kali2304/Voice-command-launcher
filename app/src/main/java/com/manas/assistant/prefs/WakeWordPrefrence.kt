package com.manas.assistant.prefs

import android.content.Context
import androidx.core.content.edit

/**
 * Single source of truth for the wake word setting.
 * Stored in SharedPreferences — persists across app restarts.
 *
 * The user sets just the name (e.g. "jarvis").
 * The full phrase ("hey jarvis") is built by [fullPhrase].
 */
object WakeWordPreferences {

    private const val PREFS_NAME = "manas_prefs"
    private const val KEY_WAKE_WORD = "wake_word"
    private const val DEFAULT_WAKE_WORD = "jarvis"

    /** The raw word the user typed — e.g. "jarvis" */
    fun getWakeWord(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_WAKE_WORD, DEFAULT_WAKE_WORD)
            ?.lowercase()
            ?.trim()
            ?: DEFAULT_WAKE_WORD
    }

    /** Save a new wake word. Input is lowercased and trimmed automatically. */
    fun setWakeWord(context: Context, word: String) {
        val cleaned = word.lowercase().trim()
        if (cleaned.isBlank()) return  // don't save empty string
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putString(KEY_WAKE_WORD, cleaned) }
    }

    /**
     * The full detection phrase — always "hey {word}".
     * This is what Vosk's grammar listens for.
     * e.g. "hey jarvis"
     */
    fun fullPhrase(context: Context): String {
        return "hey ${getWakeWord(context)}"
    }

    /**
     * The Vosk grammar JSON for wake word mode.
     * Includes the full phrase, the word alone, "hey" alone,
     * and [unk] so unrecognised audio doesn't crash the recognizer.
     */
    fun buildGrammar(context: Context): String {
        val word = getWakeWord(context)
        val phrase = "hey $word"
        return """["$phrase", "hey", "$word", "[unk]"]"""
    }

    /**
     * Human-readable label for the UI status text.
     * e.g. "Say Hey Jarvis"
     */
    fun displayPhrase(context: Context): String {
        val word = getWakeWord(context)
        return "Say Hey ${word.replaceFirstChar { it.uppercase() }}"
    }
}