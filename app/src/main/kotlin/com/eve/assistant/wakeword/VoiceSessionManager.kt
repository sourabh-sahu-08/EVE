package com.eve.assistant.wakeword

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

private const val TAG = "VoiceSessionManager"
private const val RESUME_DELAY_MS = 800L

/**
 * Coordinates the hand-off between the three audio consumers:
 *
 *   WakeWordService (AudioRecord) -> SpeechRecognitionManager -> TTS -> back to WakeWordService
 *
 * Only one component owns the microphone at any instant.
 */
class VoiceSessionManager(
    private val context: Context,
    private val onWakeWordDetected: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var isStarted = false

    fun start() {
        if (isStarted) return
        isStarted = true
        WakeWordService.events
            .onEach { event ->
                WakeWordManager.onServiceEvent(event)
                if (event is WakeWordEvent.Detected) {
                    Log.i(TAG, "Hey Eve detected -> triggering SpeechRecognizer")
                    scope.launch(Dispatchers.Main) {
                        onWakeWordDetected()
                    }
                }
            }
            .launchIn(scope)
        Log.d(TAG, "VoiceSessionManager started")
    }

    /**
     * Called by HomeViewModel when voice interaction / TTS / error completes.
     * Resumes wake word capture only if Always-On Listening is still enabled and paused.
     */
    fun onInteractionComplete() {
        val current = WakeWordManager.state.value
        if (current != WakeWordState.PAUSED && current != WakeWordState.DETECTED) return
        if (!WakeWordSettings(context).isAlwaysOnEnabled) return

        scope.launch {
            Log.d(TAG, "Interaction complete — resuming wake word in ${RESUME_DELAY_MS}ms")
            delay(RESUME_DELAY_MS)
            WakeWordManager.resumeAfterSpeech(context)
        }
    }

    /** Backwards-compatible alias for TTS completion. */
    fun onTtsDone() = onInteractionComplete()

    fun stop() {
        isStarted = false
    }
}
