package com.manas.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.NotificationCompat
import com.manas.assistant.MainActivity
import com.manas.assistant.data.ActionType
import com.manas.assistant.executor.ActionExecutor
import com.manas.assistant.parser.CommandParser
import com.manas.assistant.prefs.WakeWordPreferences
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService

class WakeWordService : Service() {

    enum class ListenMode { WAKE_WORD, COMMAND }

    // Single free-form recognizer — no grammar, handles both wake + command
    private var model: Model? = null
    private var recognizer: Recognizer? = null

    // Guard against double model load (START_STICKY can re-trigger onStartCommand)
    @Volatile private var modelLoaded = false

    @Volatile private var currentMode = ListenMode.WAKE_WORD
    private var audioRecord: AudioRecord? = null
    private var listeningThread: Thread? = null
    @Volatile private var isRunning = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var commandTimeoutRunnable: Runnable? = null
    private val COMMAND_TIMEOUT_MS = 5000L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> pauseListening()
                Intent.ACTION_SCREEN_ON  -> resumeListening()
            }
        }
    }

    companion object {
        const val ACTION_WAKE_DETECTED  = "com.manas.assistant.WAKE_DETECTED"
        const val ACTION_COMMAND_RESULT = "com.manas.assistant.COMMAND_RESULT"
        const val ACTION_BACK_TO_WAKE   = "com.manas.assistant.BACK_TO_WAKE"
        const val ACTION_WAKE_LABEL     = "com.manas.assistant.WAKE_LABEL"
        const val EXTRA_COMMAND_TEXT    = "command_text"
        const val EXTRA_FEEDBACK_LABEL  = "feedback_label"
        const val EXTRA_DISPLAY_PHRASE  = "display_phrase"
        const val CHANNEL_ID            = "manas_wake_word"
        const val NOTIF_ID              = 1
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerScreenReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "RELOAD_WAKE_WORD") {
            reloadWakeWord()
            return START_STICKY
        }
        startForeground(NOTIF_ID, buildNotification(WakeWordPreferences.displayPhrase(this)))
        loadModelAndStart()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        modelLoaded = false
        stopListeningLoop()
        unregisterReceiver(screenReceiver)
        recognizer?.close()
        model?.close()
        recognizer = null
        model = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ─────────────────────────────────────────────────────────────────────────
    // Model loading — guarded against double init
    // ─────────────────────────────────────────────────────────────────────────

    private fun loadModelAndStart() {
        // Guard: if START_STICKY re-triggers onStartCommand, don't load twice
        if (modelLoaded) {
            Log.d("WakeWordService", "Model already loaded — skipping duplicate start")
            return
        }

        StorageService.unpack(
            this, "model", "model",
            { loadedModel ->
                // Double-check inside callback too — async race condition possible
                if (modelLoaded) {
                    Log.d("WakeWordService", "Model loaded twice — discarding duplicate")
                    loadedModel.close()
                    return@unpack
                }

                modelLoaded = true
                this.model = loadedModel

                // Single free-form recognizer — no grammar string
                // This is the critical fix: free-form recognizer can hear any word
                // including both the wake phrase and any command
                recognizer = Recognizer(loadedModel, 16000.0f)
                Log.d("WakeWordService", "✅ Model loaded — free-form recognizer created")

                currentMode = ListenMode.WAKE_WORD
                startListeningLoop()

                sendBroadcast(Intent(ACTION_WAKE_LABEL).apply {
                    putExtra(EXTRA_DISPLAY_PHRASE, WakeWordPreferences.displayPhrase(this@WakeWordService))
                })
            },
            { exception ->
                Log.e("WakeWordService", "Model load failed: ${exception.message}")
                modelLoaded = false  // allow retry
            }
        )
    }

    fun reloadWakeWord() {
        // No recognizer rebuild needed with free-form — just update mode and UI
        currentMode = ListenMode.WAKE_WORD
        updateNotification(WakeWordPreferences.displayPhrase(this))
        sendBroadcast(Intent(ACTION_WAKE_LABEL).apply {
            putExtra(EXTRA_DISPLAY_PHRASE, WakeWordPreferences.displayPhrase(this@WakeWordService))
        })
        Log.d("WakeWordService", "Wake word updated to: ${WakeWordPreferences.fullPhrase(this)}")
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Audio loop
    // ─────────────────────────────────────────────────────────────────────────

    @android.annotation.SuppressLint("MissingPermission")
    private fun startListeningLoop() {
        if (isRunning) return

        var bufferSize = AudioRecord.getMinBufferSize(
            16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (bufferSize <= 0) bufferSize = 8192
        bufferSize *= 4

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize
        )

        audioRecord?.startRecording()
        isRunning = true

        listeningThread = Thread {
            val buffer = ShortArray(bufferSize)
            Log.d("WakeWordService", "🎤 Audio loop started")

            while (isRunning) {
                try {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: break
                    if (read <= 0) continue

                    val rec = recognizer ?: continue

                    if (rec.acceptWaveForm(buffer, read)) {
                        val text = extractText(rec.result).trim()
                        if (text.isNotBlank()) {
                            Log.d("WakeWordService", "[${currentMode.name}] Final: '$text'")
                            handleFinalResult(text)
                        }
                    } else {
                        val partial = extractPartial(rec.partialResult).trim()
                        if (partial.isNotBlank()) {
                            Log.d("WakeWordService", "[${currentMode.name}] Partial: '$partial'")
                            handlePartialResult(partial)
                        }
                    }
                } catch (e: Exception) {
                    if (isRunning) Log.e("WakeWordService", "Loop error: ${e.message}")
                }
            }
            releaseAudioRecord()
        }
        listeningThread?.start()
    }

    private fun stopListeningLoop() {
        isRunning = false
        listeningThread?.interrupt()
        listeningThread = null
        releaseAudioRecord()
    }

    private fun releaseAudioRecord() {
        try {
            audioRecord?.stop()
            audioRecord?.release()
            audioRecord = null
        } catch (e: Exception) {
            Log.e("WakeWordService", "AudioRecord release error: ${e.message}")
        }
    }

    private fun pauseListening() {
        stopListeningLoop()
        updateNotification("Paused — screen off")
        Log.d("WakeWordService", "Paused (screen off)")
    }

    private fun resumeListening() {
        if (!isRunning && model != null) {
            updateNotification(WakeWordPreferences.displayPhrase(this))
            startListeningLoop()
            Log.d("WakeWordService", "Resumed (screen on)")
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Result routing
    // ─────────────────────────────────────────────────────────────────────────

    private fun handleFinalResult(text: String) {
        when (currentMode) {
            ListenMode.WAKE_WORD -> {
                if (isWakePhrase(text)) {
                    mainHandler.post { onWakeWordDetected() }
                }
            }
            ListenMode.COMMAND -> {
                val cleaned = stripWakePhrase(text)
                if (cleaned.isNotBlank()) {
                    mainHandler.post { onCommandReceived(cleaned) }
                }
            }
        }
    }

    private fun handlePartialResult(partial: String) {
        when (currentMode) {
            ListenMode.WAKE_WORD -> {
                if (isWakePhrase(partial)) {
                    mainHandler.post { onWakeWordDetected() }
                }
            }
            ListenMode.COMMAND -> {
                mainHandler.post {
                    sendBroadcast(Intent(ACTION_COMMAND_RESULT).apply {
                        putExtra(EXTRA_COMMAND_TEXT, partial)
                        putExtra("is_partial", true)
                    })
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Wake word
    // ─────────────────────────────────────────────────────────────────────────

    private fun isWakePhrase(text: String): Boolean {
        val lower  = text.lowercase()
        val phrase = WakeWordPreferences.fullPhrase(this)   // "hey jarvis"
        val word   = WakeWordPreferences.getWakeWord(this)  // "jarvis"
        return lower.contains(phrase) || lower.contains(word)
    }

    private fun stripWakePhrase(text: String): String {
        val phrase = WakeWordPreferences.fullPhrase(this)
        val word   = WakeWordPreferences.getWakeWord(this)
        return text.lowercase()
            .replace(phrase, "")
            .replace(word, "")
            .replace("hey", "")
            .trim()
    }

    private fun onWakeWordDetected() {
        if (currentMode == ListenMode.COMMAND) return

        Log.d("WakeWordService", "✅ Wake word detected — COMMAND mode")
        currentMode = ListenMode.COMMAND

        vibrate()
        sendBroadcast(Intent(ACTION_WAKE_DETECTED))
        updateNotification("Listening for command...")

        commandTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        commandTimeoutRunnable = Runnable {
            Log.d("WakeWordService", "Command timeout — back to wake")
            switchToWakeMode()
        }
        mainHandler.postDelayed(commandTimeoutRunnable!!, COMMAND_TIMEOUT_MS)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Command
    // ─────────────────────────────────────────────────────────────────────────

    private fun onCommandReceived(text: String) {
        commandTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        Log.d("WakeWordService", "✅ Command: '$text'")

        val intentData    = CommandParser.parse(text)
        val feedbackLabel = buildFeedbackLabel(intentData)

        sendBroadcast(Intent(ACTION_COMMAND_RESULT).apply {
            putExtra(EXTRA_COMMAND_TEXT, text)
            putExtra(EXTRA_FEEDBACK_LABEL, feedbackLabel)
            putExtra("is_partial", false)
        })

        ActionExecutor.execute(this, intentData)
        mainHandler.postDelayed({ switchToWakeMode() }, 2500)
    }

    private fun switchToWakeMode() {
        Log.d("WakeWordService", "Switching back to WAKE_WORD mode")
        currentMode = ListenMode.WAKE_WORD
        val phrase = WakeWordPreferences.displayPhrase(this)
        updateNotification(phrase)
        sendBroadcast(Intent(ACTION_BACK_TO_WAKE).apply {
            putExtra(EXTRA_DISPLAY_PHRASE, phrase)
        })
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────────────────

    private fun vibrate() {
        try {
            val v = getSystemService(Vibrator::class.java)
            v?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            Log.e("WakeWordService", "Vibration error: ${e.message}")
        }
    }

    private fun buildFeedbackLabel(intent: com.manas.assistant.data.IntentData): String {
        return when (intent.action) {
            ActionType.OPEN_APP ->
                "Opening ${intent.appName?.replaceFirstChar { it.uppercase() } ?: "app"}"
            ActionType.PLAY_MUSIC         -> "Playing: ${intent.query ?: "track"}"
            ActionType.SEND_WHATSAPP      -> "Messaging ${intent.contactName ?: "contact"}"
            ActionType.SET_ALARM          -> "Setting alarm"
            ActionType.DISABLE_ALL_ALARMS -> "Turning off all alarms"
            ActionType.ENABLE_ALARM       -> "Enabling alarm"
            ActionType.DISABLE_ALARM      -> "Disabling alarm"
            ActionType.UNKNOWN            -> "Didn't catch that"
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "Manas Assistant", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Wake word detection"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Manas")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(tap)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun registerScreenReceiver() {
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
    }

    private fun extractText(json: String): String =
        try { JSONObject(json).optString("text", "") } catch (e: Exception) { "" }

    private fun extractPartial(json: String): String =
        try { JSONObject(json).optString("partial", "") } catch (e: Exception) { "" }
}