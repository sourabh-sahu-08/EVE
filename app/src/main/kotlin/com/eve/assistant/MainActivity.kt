package com.eve.assistant

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.eve.assistant.ui.theme.EVETheme
import com.eve.assistant.wakeword.WakeWordCrashGuard
import com.eve.assistant.wakeword.WakeWordManager
import com.eve.assistant.wakeword.WakeWordSettings
import com.eve.assistant.wakeword.WakeWordState

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    handleAutoStartWakeWord(intent)

    enableEdgeToEdge()
    setContent {
      EVETheme {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background
        ) {
          MainNavigation()
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleAutoStartWakeWord(intent)
  }

  private fun handleAutoStartWakeWord(intent: Intent?) {
    WakeWordManager.refreshAvailability(this)
    val autoStart = intent?.getBooleanExtra("auto_start_wake_word", false) == true
    val settings = WakeWordSettings(this)
    val state = WakeWordManager.state.value
    if (settings.isAlwaysOnEnabled &&
        !WakeWordCrashGuard.isUnavailable(this) &&
        (state == WakeWordState.IDLE || state == WakeWordState.ERROR) &&
        (autoStart || state == WakeWordState.IDLE)
    ) {
      WakeWordManager.startListening(this)
    }
  }
}
