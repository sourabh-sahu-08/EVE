package com.eve.assistant.ui.settings

import com.eve.assistant.ui.home.FakeTextToSpeechEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeTtsEngine: FakeTextToSpeechEngine
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeTtsEngine = FakeTextToSpeechEngine()
        viewModel = SettingsViewModel(fakeTtsEngine)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun initialState_hasSensibleDefaults() = runTest {
        val state = viewModel.uiState.first()
        // Always-On listening must require explicit user opt-in (Android 15 FGS rules)
        assertFalse(state.isWakeWordEnabled)
        assertTrue(state.isHapticFeedbackEnabled)
        assertFalse(state.isFloatingOverlayEnabled)
        assertEquals(VoicePersonality.NOVA, state.selectedVoice)
        assertEquals(1.0f, state.speechRate, 0.01f)
        assertEquals(1.0f, state.pitchMultiplier, 0.01f)
    }

    @Test
    fun toggles_updateStateCorrectly() = runTest {
        viewModel.setWakeWordEnabled(true)
        assertTrue(viewModel.uiState.value.isWakeWordEnabled)

        viewModel.setWakeWordEnabled(false)
        assertFalse(viewModel.uiState.value.isWakeWordEnabled)

        viewModel.setHapticFeedbackEnabled(false)
        assertFalse(viewModel.uiState.value.isHapticFeedbackEnabled)

        viewModel.setContinuousListeningEnabled(true)
        assertTrue(viewModel.uiState.value.isContinuousListeningEnabled)
    }

    @Test
    fun voiceAndAcoustic_updateStateAndEngineCorrectly() = runTest {
        viewModel.selectVoice(VoicePersonality.ECHO)
        assertEquals(VoicePersonality.ECHO, viewModel.uiState.value.selectedVoice)
        assertEquals(VoicePersonality.ECHO, fakeTtsEngine.selectedPersonality)

        viewModel.setSpeechRate(1.25f)
        assertEquals(1.25f, viewModel.uiState.value.speechRate, 0.01f)
        assertEquals(1.25f, fakeTtsEngine.currentRate, 0.01f)

        viewModel.setPitchMultiplier(0.9f)
        assertEquals(0.9f, viewModel.uiState.value.pitchMultiplier, 0.01f)
        assertEquals(0.9f, fakeTtsEngine.currentPitch, 0.01f)
    }

    @Test
    fun testVoiceSynthesis_invokesTtsEngine() = runTest {
        viewModel.testVoiceSynthesis()
        assertNotNull(fakeTtsEngine.lastSpokenText)
        assertTrue(fakeTtsEngine.lastSpokenText!!.contains("operational"))

        viewModel.stopVoiceSynthesis()
        assertTrue(fakeTtsEngine.stopCalled)
    }

    @Test
    fun resetToDefaults_restoresDefaults() = runTest {
        viewModel.selectVoice(VoicePersonality.SOL)
        viewModel.setWakeWordEnabled(true)
        viewModel.resetToDefaults()

        val state = viewModel.uiState.value
        assertEquals(VoicePersonality.NOVA, state.selectedVoice)
        assertFalse(state.isWakeWordEnabled)
        assertEquals(VoicePersonality.NOVA, fakeTtsEngine.selectedPersonality)
    }
}
