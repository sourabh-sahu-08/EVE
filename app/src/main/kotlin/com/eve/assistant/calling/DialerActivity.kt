package com.eve.assistant.calling

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eve.assistant.MainActivity
import com.eve.assistant.calling.model.ActiveCallState
import com.eve.assistant.calling.model.CallStateEnum
import com.eve.assistant.calling.service.CallStateHolder
import com.eve.assistant.ui.components.EveIcons
import com.eve.assistant.ui.components.GlassCard
import com.eve.assistant.ui.theme.EVETheme
import com.eve.assistant.ui.theme.ElectricCyan
import com.eve.assistant.ui.theme.EmeraldLight
import com.eve.assistant.ui.theme.NeonAmber
import com.eve.assistant.ui.theme.NeonRed
import com.eve.assistant.ui.theme.SpaceBlack
import com.eve.assistant.ui.theme.SpaceBlackLight

/**
 * Handles ACTION_DIAL intents and provides a complete standalone dial pad, in-call controls,
 * and user-initiated default dialer role registration.
 */
class DialerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_SHOW_ACTIVE_CALL = "extra_show_active_call"
    }

    private lateinit var callManager: CallManager
    private var initialNumber = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        callManager = AndroidCallManager(this)

        handleIntent(intent)
        applyLockScreenPolicy(intent)

        setContent {
            EVETheme {
                DialerScreen(
                    callManager = callManager,
                    initialDialNumber = initialNumber.value,
                    onRequestRole = { requestDefaultDialerRole() },
                    onNavigateToApp = {
                        val intent = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        startActivity(intent)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        applyLockScreenPolicy(intent)
    }

    private fun applyLockScreenPolicy(intent: Intent?) {
        val showActiveCall = intent?.getBooleanExtra(EXTRA_SHOW_ACTIVE_CALL, false) == true ||
            CallStateHolder.callState.value.isCallActive
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(showActiveCall)
            setTurnScreenOn(showActiveCall)
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val dataUri = intent.data
        if (dataUri != null && dataUri.scheme == "tel") {
            val num = dataUri.schemeSpecificPart ?: ""
            if (num.isNotBlank()) {
                initialNumber.value = num
            }
        }
    }

    private fun requestDefaultDialerRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER)
                startActivity(intent)
            }
        } else {
            val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
            }
            startActivity(intent)
        }
    }
}

@Composable
fun DialerScreen(
    callManager: CallManager,
    initialDialNumber: String = "",
    onRequestRole: () -> Unit,
    onNavigateToApp: () -> Unit
) {
    val activeCallState by callManager.activeCallState.collectAsState()
    var inputNumber by remember { mutableStateOf(initialDialNumber) }
    var isDefaultDialer by remember { mutableStateOf(callManager.isDefaultDialer()) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialDialNumber) {
        if (initialDialNumber.isNotBlank()) {
            inputNumber = initialDialNumber
        }
    }

    // Refresh default dialer status periodically or on composition
    LaunchedEffect(Unit) {
        isDefaultDialer = callManager.isDefaultDialer()
    }

    val backgroundGradient = Brush.verticalGradient(
        colors = listOf(SpaceBlack, SpaceBlackLight)
    )

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color.Transparent
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundGradient)
                .padding(horizontal = 20.dp, vertical = 24.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top App Bar / Header
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "EVE DIALER",
                            color = ElectricCyan,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 1.5.sp
                        )

                        ElevatedButton(
                            onClick = onNavigateToApp,
                            colors = ButtonDefaults.elevatedButtonColors(
                                containerColor = Color.White.copy(alpha = 0.1f),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(text = "Assistant", fontSize = 12.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Default Dialer Role Status Pill
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (isDefaultDialer) EmeraldLight.copy(alpha = 0.15f)
                                else NeonAmber.copy(alpha = 0.15f)
                            )
                            .clickable { if (!isDefaultDialer) onRequestRole() }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isDefaultDialer) EmeraldLight else NeonAmber)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isDefaultDialer) "Default Dialer: Active" else "Tap to set as Default Dialer",
                            color = if (isDefaultDialer) EmeraldLight else NeonAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Active Call or Terminal Error Banner
                AnimatedVisibility(visible = activeCallState.isCallActive || activeCallState.isTerminalError) {
                    ActiveCallBanner(
                        state = activeCallState,
                        onAnswer = { callManager.answerCall() },
                        onReject = { callManager.rejectCall() },
                        onHangUp = { callManager.hangUp() },
                        onToggleMute = { callManager.setMuted(!activeCallState.isMuted) },
                        onToggleSpeaker = { callManager.setSpeakerOn(!activeCallState.isSpeakerOn) }
                    )
                }

                // Number Display
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = inputNumber.ifEmpty { "Enter Number" },
                        color = if (inputNumber.isEmpty()) Color.White.copy(alpha = 0.3f) else Color.White,
                        fontSize = if (inputNumber.length > 14) 26.sp else 34.sp,
                        fontWeight = FontWeight.Light,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )

                    if (feedbackMessage != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = feedbackMessage!!,
                            color = NeonAmber,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                // Dialpad Grid (3x4)
                DialpadGrid(
                    onDigit = { digit ->
                        if (inputNumber.length < 24) inputNumber += digit
                    },
                    onBackspace = {
                        if (inputNumber.isNotEmpty()) inputNumber = inputNumber.dropLast(1)
                    },
                    onCall = {
                        if (inputNumber.isBlank()) {
                            val last = callManager.getLastOutgoingNumber()
                            if (last != null) inputNumber = last
                            return@DialpadGrid
                        }
                        when (val res = callManager.placeCall(inputNumber)) {
                            is PlaceCallResult.Success -> {
                                feedbackMessage = if (res.confirmedByTelecom) {
                                    "Calling..."
                                } else {
                                    "Call request sent to Android phone service."
                                }
                            }
                            is PlaceCallResult.EmergencyRedirect -> {
                                feedbackMessage = "Routed to platform emergency service."
                            }
                            is PlaceCallResult.PermissionRequired -> {
                                feedbackMessage = "CALL_PHONE permission required."
                            }
                            is PlaceCallResult.Error -> {
                                feedbackMessage = res.message
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun ActiveCallBanner(
    state: ActiveCallState,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = state.remoteDisplayName.ifBlank { state.remoteNumber.ifBlank { "Unknown Caller" } },
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(4.dp))

            val stateLabel = when (state.callState) {
                CallStateEnum.RINGING -> "INCOMING CALL"
                CallStateEnum.DIALING -> "DIALING..."
                CallStateEnum.CONNECTING -> "CONNECTING..."
                CallStateEnum.ACTIVE -> "CONNECTED: ${formatDuration(state.durationSeconds)}"
                CallStateEnum.HOLDING -> "ON HOLD"
                CallStateEnum.REJECTED -> state.errorMessage ?: "CALL REJECTED"
                CallStateEnum.FAILED -> state.errorMessage ?: "CALL FAILED"
                CallStateEnum.DISCONNECTING,
                CallStateEnum.DISCONNECTED -> "CALL ENDED"
                else -> ""
            }

            Text(
                text = stateLabel,
                color = when (state.callState) {
                    CallStateEnum.ACTIVE -> EmeraldLight
                    CallStateEnum.REJECTED, CallStateEnum.FAILED -> NeonRed
                    else -> ElectricCyan
                },
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (state.isTerminalError) {
                // Terminal failure/rejection message only
            } else if (state.isIncomingRinging) {
                // Incoming Call: Answer & Reject Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ElevatedButton(
                        onClick = onReject,
                        colors = ButtonDefaults.elevatedButtonColors(containerColor = NeonRed),
                        shape = CircleShape,
                        modifier = Modifier.size(60.dp)
                    ) {
                        Icon(EveIcons.CallEnd, contentDescription = "Reject", tint = Color.White)
                    }

                    ElevatedButton(
                        onClick = onAnswer,
                        colors = ButtonDefaults.elevatedButtonColors(containerColor = EmeraldLight),
                        shape = CircleShape,
                        modifier = Modifier.size(60.dp)
                    ) {
                        Icon(EveIcons.Phone, contentDescription = "Answer", tint = Color.White)
                    }
                }
            } else {
                // Active / Dialing Call: Mute, Speaker, Hangup
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onToggleMute,
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(if (state.isMuted) NeonAmber.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.1f))
                    ) {
                        Icon(
                            if (state.isMuted) EveIcons.MicOff else EveIcons.Mic,
                            contentDescription = "Mute",
                            tint = if (state.isMuted) NeonAmber else Color.White
                        )
                    }

                    ElevatedButton(
                        onClick = onHangUp,
                        colors = ButtonDefaults.elevatedButtonColors(containerColor = NeonRed),
                        shape = CircleShape,
                        modifier = Modifier.size(60.dp)
                    ) {
                        Icon(EveIcons.CallEnd, contentDescription = "Hang Up", tint = Color.White)
                    }

                    IconButton(
                        onClick = onToggleSpeaker,
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(if (state.isSpeakerOn) ElectricCyan.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.1f))
                    ) {
                        Icon(
                            if (state.isSpeakerOn) EveIcons.VolumeUp else EveIcons.VolumeOff,
                            contentDescription = "Speaker",
                            tint = if (state.isSpeakerOn) ElectricCyan else Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DialpadGrid(
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onCall: () -> Unit
) {
    val dialKeys = listOf(
        listOf("1" to "", "2" to "ABC", "3" to "DEF"),
        listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
        listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
        listOf("*" to "", "0" to "+", "#" to "")
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        dialKeys.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                row.forEach { (digit, letters) ->
                    DialpadButton(
                        digit = digit,
                        letters = letters,
                        onClick = { onDigit(digit) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Bottom Action Row: Empty, Call Button (large green), Backspace Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Empty placeholder for balance
            Box(modifier = Modifier.size(68.dp))

            // Call Button
            ElevatedButton(
                onClick = onCall,
                colors = ButtonDefaults.elevatedButtonColors(containerColor = EmeraldLight),
                shape = CircleShape,
                modifier = Modifier.size(68.dp)
            ) {
                Icon(
                    imageVector = EveIcons.Phone,
                    contentDescription = "Call",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp)
                )
            }

            // Backspace Button
            IconButton(
                onClick = onBackspace,
                modifier = Modifier.size(68.dp)
            ) {
                Icon(
                    imageVector = EveIcons.DeleteForever,
                    contentDescription = "Backspace",
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(26.dp)
                )
            }
        }
    }
}

@Composable
fun DialpadButton(
    digit: String,
    letters: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = digit,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (letters.isNotBlank()) {
                Text(
                    text = letters,
                    color = Color.White.copy(alpha = 0.4f),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp
                )
            }
        }
    }
}

private fun formatDuration(seconds: Long): String {
    val mins = seconds / 60
    val secs = seconds % 60
    return "%02d:%02d".format(mins, secs)
}
