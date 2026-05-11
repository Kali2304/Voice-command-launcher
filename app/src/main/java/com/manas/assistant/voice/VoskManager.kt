package com.manas.assistant.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService

class VoskManager(private val context: Context) {

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var recordingThread: Thread? = null
    private var isRecording = false
    private var lastSpoken = ""

    private val mainHandler = Handler(Looper.getMainLooper())

    fun init(onReady: () -> Unit) {
        StorageService.unpack(
            context,
            "model",
            "model",
            { model ->
                this.model = model
                recognizer = Recognizer(model, 16000.0f)
                Log.d("VOSK", "Model loaded successfully")
                onReady()
            },
            { exception ->
                Log.e("VOSK", "Model unpack failed: ${exception.message}")
            }
        )
    }

    // ✅ onPartial fires on every partial result — used to show live words in UI
    // ✅ onResult fires when Vosk finalises a sentence — used to parse + execute
    // Both callbacks are dispatched to the main thread — safe to update UI directly
    fun startListening(
        onPartial: (String) -> Unit = {},
        onResult: (String) -> Unit
    ) {
        if (recognizer == null) {
            Log.e("VOSK", "Recognizer not initialized — call init() first")
            return
        }

        var bufferSize = AudioRecord.getMinBufferSize(
            16000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (bufferSize <= 0) bufferSize = 8192
        bufferSize *= 4

        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            16000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        try {
            audioRecord.startRecording()
            isRecording = true
            Log.d("VOSK", "Recording started")

            recordingThread = Thread {
                val buffer = ShortArray(bufferSize)

                while (isRecording) {
                    try {
                        val read = audioRecord.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            if (recognizer!!.acceptWaveForm(buffer, read)) {
                                val text = extractText(recognizer!!.result)
                                Log.d("VOSK_RESULT", "Final: $text")
                                handleResult(text, onResult)
                            } else {
                                val partial = extractPartial(recognizer!!.partialResult)
                                if (partial.isNotBlank()) {
                                    Log.d("VOSK_PARTIAL", partial)
                                    mainHandler.post { onPartial(partial) }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("VOSK", "Audio loop error: ${e.message}")
                    }
                }

                try {
                    audioRecord.stop()
                    audioRecord.release()
                    Log.d("VOSK", "Recording stopped and released")
                } catch (e: Exception) {
                    Log.e("VOSK", "Stop/release error: ${e.message}")
                }
            }

            recordingThread?.start()

        } catch (e: Exception) {
            Log.e("VOSK", "Failed to start recording: ${e.message}")
        }
    }

    private fun handleResult(text: String, onResult: (String) -> Unit) {
        val cleaned = text.trim()
        if (cleaned.isNotBlank() && cleaned != lastSpoken) {
            lastSpoken = cleaned
            Thread {
                Thread.sleep(2000)
                if (lastSpoken == cleaned) lastSpoken = ""
            }.start()
            Log.d("VOICE_COMMAND", "Heard: $cleaned")
            mainHandler.post { onResult(cleaned) }
        }
    }

    fun stop() {
        isRecording = false
        recordingThread?.interrupt()
        recordingThread = null
    }

    fun release() {
        stop()
        recognizer?.close()
        recognizer = null
        model?.close()
        model = null
        Log.d("VOSK", "Resources released")
    }

    private fun extractText(json: String): String =
        try { JSONObject(json).optString("text", "") } catch (e: Exception) { "" }

    private fun extractPartial(json: String): String =
        try { JSONObject(json).optString("partial", "") } catch (e: Exception) { "" }
}