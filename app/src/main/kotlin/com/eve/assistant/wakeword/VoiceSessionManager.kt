package com.eve.assistant.wakeword

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    private var scope: CoroutineScope? = null
    private var collectionJob: Job? = null
    private var resumeJob: Job? = null
    private var isStarted = false

    fun start() {
        if (isStarted) return
        isStarted = true
        val activeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = activeScope
        collectionJob = WakeWordService.events
            .onEach { event ->
                WakeWordManager.onServiceEvent(event)
                if (event is WakeWordEvent.Detected) {
                    runCatching { Log.i(TAG, "Hey Eve detected -> triggering SpeechRecognizer") }
                    activeScope.launch(Dispatchers.Main) {
                        onWakeWordDetected()
                    }
                }
            }
            .launchIn(activeScope)
        runCatching { Log.d(TAG, "VoiceSessionManager started") }
    }

    /**
     * Called by HomeViewModel when voice interaction / TTS / error completes.
     * Resumes wake word capture only if Always-On Listening is still enabled and paused.
     */
    fun onInteractionComplete() {
        val current = WakeWordManager.state.value
        if (current != WakeWordState.PAUSED && current != WakeWordState.DETECTED) return
        if (!WakeWordSettings(context).isAlwaysOnEnabled) return

        val activeScope = scope ?: return
        resumeJob?.cancel()
        resumeJob = activeScope.launch {
            runCatching { Log.d(TAG, "Interaction complete — resuming wake word in ${RESUME_DELAY_MS}ms") }
            delay(RESUME_DELAY_MS)
            WakeWordManager.resumeAfterSpeech(context)
        }
    }

    /** Backwards-compatible alias for TTS completion. */
    fun onTtsDone() = onInteractionComplete()

    fun stop() {
        isStarted = false
        resumeJob?.cancel()
        resumeJob = null
        collectionJob?.cancel()
        collectionJob = null
        scope?.cancel()
        scope = null
    }
}
