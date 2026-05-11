package com.manas.assistant.data

enum class ActionType {
    OPEN_APP,
    PLAY_MUSIC,
    SEND_WHATSAPP,
    SET_ALARM,
    ENABLE_ALARM,
    DISABLE_ALARM,
    DISABLE_ALL_ALARMS,
    UNKNOWN
}

data class IntentData(
    val action: ActionType,
    val appName: String? = null,
    val query: String? = null,       // used for music search ("believer imagine dragons")
    val contactName: String? = null, // used for SEND_WHATSAPP
    val messageBody: String? = null, // used for SEND_WHATSAPP
    val alarmHour: Int? = null,      // used for alarm actions (0–23)
    val alarmMinute: Int? = null     // used for alarm actions (0–59)
    // ✅ Removed songName and artistName — duplicate of query, never used by parser or executor
)