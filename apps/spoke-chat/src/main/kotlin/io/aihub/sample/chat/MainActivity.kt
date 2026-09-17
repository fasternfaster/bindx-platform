package io.aihub.sample.chat

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.core.content.ContextCompat
import org.bindx.client.BindXClient
import io.aihub.sample.chat.ui.ChatScreen
import io.aihub.sample.chat.viewmodel.ChatViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: ChatViewModel by viewModels()

    // Automated Voice Test Broadcast Receiver
    private val testVoiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                "io.aihub.sample.chat.TEST_VOICE_TURN" -> {
                    val mockPrompt = intent.getStringExtra("mock_speech") ?: "Explain how quantum computing works in simple words."
                    Log.i("SpokeChat", "Received TEST_VOICE_TURN intent with prompt: $mockPrompt")
                    viewModel.simulateVoiceTurn(mockPrompt)
                }
                "io.aihub.sample.chat.TEST_HUB_STT" -> {
                    val phrase = intent.getStringExtra("text") ?: "Hello from AI Hub."
                    Log.i("SpokeChat", "Received TEST_HUB_STT intent with text: $phrase")
                    viewModel.testHubSttTurn(phrase)
                }
                "io.aihub.sample.chat.TEST_PLATFORM_STT_FALLBACK" -> {
                    val phrase = intent.getStringExtra("text") ?: "Platform speech fallback."
                    Log.i("SpokeChat", "Received TEST_PLATFORM_STT_FALLBACK intent with text: $phrase")
                    viewModel.testPlatformSttFallback(phrase)
                }
                "io.aihub.sample.chat.TEST_TTS_SPEAK" -> {
                    val text = intent.getStringExtra("text") ?: "AI Hub neural speech synthesis is operational."
                    val userPrompt = intent.getStringExtra("user_prompt")
                    val voice = intent.getStringExtra("voice") ?: intent.getStringExtra("modelId")
                    Log.i("SpokeChat", "Received TEST_TTS_SPEAK intent with text: $text, userPrompt: $userPrompt, voice: $voice")
                    viewModel.postAssistantSpeech(text, userPrompt, voice)
                }
            }
        }
    }

    // Attachment & Permission Launchers
    private val pickDocumentLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { viewModel.handleDocumentUri(it) }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { viewModel.handleImageUri(it) }
    }

    private val requestRecordAudioLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted) {
            viewModel.startVoiceMode()
        } else {
            Toast.makeText(this, "Microphone permission required for speech dictation", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Register test broadcast receiver
        val filter = IntentFilter().apply {
            addAction("io.aihub.sample.chat.TEST_VOICE_TURN")
            addAction("io.aihub.sample.chat.TEST_HUB_STT")
            addAction("io.aihub.sample.chat.TEST_PLATFORM_STT_FALLBACK")
            addAction("io.aihub.sample.chat.TEST_TTS_SPEAK")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.registerReceiver(this, testVoiceReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(testVoiceReceiver, filter)
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ChatScreen(
                    viewModel = viewModel,
                    onAttachImageClick = { pickImageLauncher.launch("image/*") },
                    onAttachFileClick = { pickDocumentLauncher.launch("*/*") },
                    onMicClick = {
                        viewModel.toggleVoiceListening(
                            hasMicPermission = ContextCompat.checkSelfPermission(
                                this,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED,
                            requestPermission = { requestRecordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                        )
                    },
                    onOpenBindXApp = {
                        val launchIntent = packageManager.getLaunchIntentForPackage("com.aihub.daemon")
                        if (launchIntent != null) {
                            startActivity(launchIntent)
                        } else {
                            BindXClient.openInstallPage(this)
                        }
                    },
                    onInstallBindXApp = {
                        BindXClient.openInstallPage(this)
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onPause()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(testVoiceReceiver)
        } catch (_: Exception) {}
    }
}
