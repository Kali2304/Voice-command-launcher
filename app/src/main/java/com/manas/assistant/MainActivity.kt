package com.manas.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.manas.assistant.prefs.WakeWordPreferences
import com.manas.assistant.service.WakeWordService
import com.manas.assistant.ui.theme.AssistantTheme
import kotlinx.coroutines.launch

// ─────────────────────────────────────────────────────────────────────────────
// States
// ─────────────────────────────────────────────────────────────────────────────

sealed class AssistantState {
    object Idle         : AssistantState()
    object Initialising : AssistantState()
    object WakeWord     : AssistantState()
    object Listening    : AssistantState()
    object Processing   : AssistantState()
    data class Executing(val label: String) : AssistantState()
}

// ─────────────────────────────────────────────────────────────────────────────
// Colors
// ─────────────────────────────────────────────────────────────────────────────

private val BgColor      = Color(0xFF0A0A0F)
private val SurfaceColor = Color(0xFF13131A)
private val IdleRing     = Color(0xFF2A2A35)
private val IdleMic      = Color(0xFF3A3A4A)
private val WakeRing     = Color(0xFF1E3A5F)
private val WakeMic      = Color(0xFF4A7BAF)
private val ListenRing   = Color(0xFF7C3AED)
private val ListenMic    = Color(0xFFA78BFA)
private val ProcessRing  = Color(0xFF10B981)
private val ProcessMic   = Color(0xFF6EE7B7)
private val ExecuteRing  = Color(0xFF3B82F6)
private val ExecuteMic   = Color(0xFF93C5FD)
private val SubtleText   = Color(0xFF444455)
private val MutedText    = Color(0xFF888899)
private val AccentPurple = Color(0xFF7C3AED)

// ─────────────────────────────────────────────────────────────────────────────
// MainActivity
// ─────────────────────────────────────────────────────────────────────────────

class MainActivity : ComponentActivity() {

    private val assistantState  = mutableStateOf<AssistantState>(AssistantState.Idle)
    private val partialText     = mutableStateOf("")
    private val finalText       = mutableStateOf("")
    private val statusLabelText = mutableStateOf("Loading...")
    private val showSettings    = mutableStateOf(false)

    // Bound service reference — used to call reloadWakeWord() directly
    private var wakeService: WakeWordService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            // WakeWordService doesn't expose a Binder, so we just track connection
            serviceBound = true
            Log.d("MainActivity", "Service connected")
        }
        override fun onServiceDisconnected(name: ComponentName) {
            serviceBound = false
            wakeService = null
        }
    }

    // ── Receives state broadcasts from WakeWordService ────────────────────────
    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WakeWordService.ACTION_WAKE_DETECTED -> {
                    assistantState.value = AssistantState.Listening
                    partialText.value = ""
                    finalText.value = ""
                }
                WakeWordService.ACTION_COMMAND_RESULT -> {
                    val text      = intent.getStringExtra(WakeWordService.EXTRA_COMMAND_TEXT) ?: ""
                    val label     = intent.getStringExtra(WakeWordService.EXTRA_FEEDBACK_LABEL)
                    val isPartial = intent.getBooleanExtra("is_partial", false)
                    if (isPartial) {
                        partialText.value = text
                    } else {
                        finalText.value = text
                        partialText.value = ""
                        assistantState.value = AssistantState.Executing(label ?: "Working...")
                    }
                }
                WakeWordService.ACTION_BACK_TO_WAKE -> {
                    val phrase = intent.getStringExtra(WakeWordService.EXTRA_DISPLAY_PHRASE)
                        ?: WakeWordPreferences.displayPhrase(context)
                    assistantState.value = AssistantState.WakeWord
                    statusLabelText.value = phrase
                    partialText.value = ""
                }
                WakeWordService.ACTION_WAKE_LABEL -> {
                    val phrase = intent.getStringExtra(WakeWordService.EXTRA_DISPLAY_PHRASE)
                        ?: WakeWordPreferences.displayPhrase(context)
                    statusLabelText.value = phrase
                    assistantState.value = AssistantState.WakeWord
                }
            }
        }
    }

    // ── Permission launchers ──────────────────────────────────────────────────

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) checkNotifPermAndStart() }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { startWakeService() }

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        registerServiceReceiver()

        // Set initial status label from saved prefs
        statusLabelText.value = WakeWordPreferences.displayPhrase(this)

        checkPermissionsAndStart()

        setContent {
            AssistantTheme {
                AssistantScreen(
                    state           = assistantState.value,
                    partialText     = partialText.value,
                    finalText       = finalText.value,
                    statusLabel     = statusLabelText.value,
                    showSettings    = showSettings.value,
                    onSettingsTap   = { showSettings.value = true },
                    onSettingsDismiss = { showSettings.value = false },
                    onWakeWordSaved = { newWord -> onWakeWordChanged(newWord) }
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(serviceReceiver)
        if (serviceBound) unbindService(serviceConnection)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Wake word change — save + reload service grammar, no restart needed
    // ─────────────────────────────────────────────────────────────────────────

    private fun onWakeWordChanged(newWord: String) {
        WakeWordPreferences.setWakeWord(this, newWord)
        val newPhrase = WakeWordPreferences.displayPhrase(this)
        statusLabelText.value = newPhrase
        showSettings.value = false

        // Tell the running service to reload its grammar with the new word
        val reloadIntent = Intent(this, WakeWordService::class.java).apply {
            action = "RELOAD_WAKE_WORD"
        }
        startService(reloadIntent)

        Log.d("MainActivity", "Wake word changed to: $newWord")
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Permissions + service start
    // ─────────────────────────────────────────────────────────────────────────

    private fun checkPermissionsAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            checkNotifPermAndStart()
        }
    }

    private fun checkNotifPermAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startWakeService()
        }
    }

    private fun startWakeService() {
        assistantState.value = AssistantState.Initialising
        startForegroundService(Intent(this, WakeWordService::class.java))
    }

    private fun registerServiceReceiver() {
        val filter = IntentFilter().apply {
            addAction(WakeWordService.ACTION_WAKE_DETECTED)
            addAction(WakeWordService.ACTION_COMMAND_RESULT)
            addAction(WakeWordService.ACTION_BACK_TO_WAKE)
            addAction(WakeWordService.ACTION_WAKE_LABEL)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(serviceReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(serviceReceiver, filter)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Root screen
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    state: AssistantState,
    partialText: String,
    finalText: String,
    statusLabel: String,
    showSettings: Boolean,
    onSettingsTap: () -> Unit,
    onSettingsDismiss: () -> Unit,
    onWakeWordSaved: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgColor)
    ) {
        // ── Settings icon — top right ─────────────────────────────────────────
        IconButton(
            onClick = onSettingsTap,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 52.dp, end = 16.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = "Settings",
                tint = Color(0xFF3A3A55),
                modifier = Modifier.size(22.dp)
            )
        }

        // ── Main content ──────────────────────────────────────────────────────
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 32.dp)
        ) {
            StatusLabel(state = state, label = statusLabel)
            Spacer(modifier = Modifier.height(48.dp))
            MicOrb(state = state)
            Spacer(modifier = Modifier.height(48.dp))

            when {
                state is AssistantState.Executing && finalText.isNotBlank() ->
                    YouSaidCard(text = finalText, feedbackLabel = state.label)
                state == AssistantState.Processing && finalText.isNotBlank() ->
                    YouSaidCard(text = finalText, feedbackLabel = "Processing...")
            }
        }

        // ── Partial text — bottom ─────────────────────────────────────────────
        if (partialText.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 48.dp)
            ) {
                Text(
                    text = partialText,
                    color = SubtleText,
                    fontSize = 13.sp,
                    fontStyle = FontStyle.Italic,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
            }
        }

        // ── Settings bottom sheet ─────────────────────────────────────────────
        if (showSettings) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onSettingsDismiss,
                sheetState = sheetState,
                containerColor = SurfaceColor,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
            ) {
                WakeWordSettingsSheet(
                    onSave = onWakeWordSaved,
                    onDismiss = onSettingsDismiss
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Wake word settings bottom sheet
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun WakeWordSettingsSheet(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var inputValue by remember {
        mutableStateOf(WakeWordPreferences.getWakeWord(context))
    }
    val isValid = inputValue.trim().isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .padding(bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Handle bar
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(0xFF2A2A3A))
        )

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "Wake Word",
            color = Color(0xFFE2E8F0),
            fontSize = 18.sp,
            fontWeight = FontWeight.W600
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "The assistant will listen for \"Hey $inputValue\"",
            color = MutedText,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Text field
        OutlinedTextField(
            value = inputValue,
            onValueChange = { inputValue = it.lowercase().trim() },
            label = { Text("Wake word", color = MutedText) },
            placeholder = { Text("e.g. jarvis", color = SubtleText) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = ImeAction.Done.let { KeyboardCapitalization.None },
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    keyboard?.hide()
                    if (isValid) onSave(inputValue.trim())
                }
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor   = AccentPurple,
                unfocusedBorderColor = Color(0xFF2A2A3A),
                focusedTextColor     = Color(0xFFE2E8F0),
                unfocusedTextColor   = Color(0xFFE2E8F0),
                cursorColor          = AccentPurple,
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Save button
        Button(
            onClick = {
                keyboard?.hide()
                if (isValid) onSave(inputValue.trim())
            },
            enabled = isValid,
            colors = ButtonDefaults.buttonColors(
                containerColor = AccentPurple,
                contentColor   = Color.White,
                disabledContainerColor = Color(0xFF2A2A3A),
                disabledContentColor   = MutedText
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text("Save", fontSize = 15.sp, fontWeight = FontWeight.W500)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Status label
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun StatusLabel(state: AssistantState, label: String) {
    val text = when (state) {
        AssistantState.Idle         -> ""
        AssistantState.Initialising -> "Loading..."
        AssistantState.WakeWord     -> label          // "Say Hey Jarvis"
        AssistantState.Listening    -> "Listening..."
        AssistantState.Processing   -> "Processing..."
        is AssistantState.Executing -> state.label
    }

    val color by animateColorAsState(
        targetValue = when (state) {
            AssistantState.WakeWord     -> WakeMic
            AssistantState.Listening    -> ListenMic
            AssistantState.Processing   -> ProcessMic
            is AssistantState.Executing -> ExecuteMic
            else                        -> MutedText
        },
        animationSpec = tween(400),
        label = "statusColor"
    )

    Text(
        text = text,
        color = color,
        fontSize = 16.sp,
        fontWeight = FontWeight.W400,
        letterSpacing = 0.03.sp,
        textAlign = TextAlign.Center
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Mic orb
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun MicOrb(state: AssistantState) {
    val ringColor by animateColorAsState(
        targetValue = when (state) {
            AssistantState.WakeWord     -> WakeRing
            AssistantState.Listening    -> ListenRing
            AssistantState.Processing   -> ProcessRing
            is AssistantState.Executing -> ExecuteRing
            else                        -> IdleRing
        },
        animationSpec = tween(400), label = "ringColor"
    )

    val micColor by animateColorAsState(
        targetValue = when (state) {
            AssistantState.WakeWord     -> WakeMic
            AssistantState.Listening    -> ListenMic
            AssistantState.Processing   -> ProcessMic
            is AssistantState.Executing -> ExecuteMic
            else                        -> IdleMic
        },
        animationSpec = tween(400), label = "micColor"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue  = 1f,
        targetValue   = if (state == AssistantState.Listening) 1.14f else 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label         = "pulseScale"
    )

    Box(contentAlignment = Alignment.Center) {
        if (state == AssistantState.Listening) {
            Box(
                modifier = Modifier
                    .size(108.dp)
                    .scale(pulseScale)
                    .clip(CircleShape)
                    .background(ListenRing.copy(alpha = 0.15f))
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(ringColor.copy(alpha = 0.18f))
        ) {
            Icon(
                imageVector        = Icons.Filled.Mic,
                contentDescription = "Status",
                tint               = micColor,
                modifier           = Modifier.size(36.dp)
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// You said card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun YouSaidCard(text: String, feedbackLabel: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "You said", color = MutedText, fontSize = 12.sp, letterSpacing = 0.05.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text       = "\"$text\"",
            color      = Color(0xFFE2E8F0),
            fontSize   = 15.sp,
            fontWeight = FontWeight.W500,
            textAlign  = TextAlign.Center,
            maxLines   = 2,
            overflow   = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text       = feedbackLabel,
            color      = ExecuteMic,
            fontSize   = 14.sp,
            fontWeight = FontWeight.W400,
            textAlign  = TextAlign.Center
        )
    }
}