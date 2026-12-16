package org.bindx.chat

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.ui.ChatScreen
import org.bindx.chat.ui.statuschrome.SPOKE_RESIDENCY_POLL_MS
import org.bindx.chat.ui.theme.ChatThemes
import org.bindx.chat.ui.theme.SpokeChatTheme
import org.bindx.chat.viewmodel.ChatViewModel
import org.bindx.client.BindXClient
import org.bindx.runtime.common.attachment.ImageAttachmentPicker
import org.bindx.runtime.common.ui.AppUpdateCheckPrompt

class MainActivity : ComponentActivity() {
    private val viewModel: ChatViewModel by viewModels()

    // Automated Voice Test Broadcast Receiver
    private val testVoiceReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                when (intent?.action) {
                    "org.bindx.chat.TEST_VOICE_TURN" -> {
                        val mockPrompt = intent.getStringExtra("mock_speech") ?: "Explain how quantum computing works in simple words."
                        Log.i("SpokeChat", "Received TEST_VOICE_TURN intent with prompt: $mockPrompt")
                        viewModel.simulateVoiceTurn(mockPrompt)
                    }

                    "org.bindx.chat.TEST_HUB_STT" -> {
                        val phrase = intent.getStringExtra("text") ?: "Hello from BindX."
                        Log.i("SpokeChat", "Received TEST_HUB_STT intent with text: $phrase")
                        viewModel.testHubSttTurn(phrase)
                    }

                    "org.bindx.chat.TEST_PLATFORM_STT_FALLBACK" -> {
                        val phrase = intent.getStringExtra("text") ?: "Platform speech fallback."
                        Log.i("SpokeChat", "Received TEST_PLATFORM_STT_FALLBACK intent with text: $phrase")
                        viewModel.testPlatformSttFallback(phrase)
                    }

                    "org.bindx.chat.TEST_STREAM_FIXTURE" -> {
                        val path = intent.getStringExtra("fixture")
                        Log.i("SpokeChat", "Received TEST_STREAM_FIXTURE path=$path")
                        viewModel.injectStreamingSpeechFixture(path)
                    }

                    "org.bindx.chat.TEST_SPEECH_IN_FIXTURE" -> {
                        val path = intent.getStringExtra("fixture")
                        val modelId = intent.getStringExtra("modelId")
                        Log.i("SpokeChat", "Received TEST_SPEECH_IN_FIXTURE path=$path modelId=$modelId")
                        if (path != null) viewModel.injectSpeechInFixture(path, modelId)
                    }

                    "org.bindx.chat.TEST_VOICE_CAPTURE" -> {
                        val enable = intent.getBooleanExtra("enable", true)
                        Log.i("SpokeChat", "Received TEST_VOICE_CAPTURE enable=$enable")
                        org.bindx.chat.audio.VoiceCapture
                            .setEnabled(this@MainActivity, enable)
                        Toast
                            .makeText(
                                this@MainActivity,
                                if (enable) "Voice capture ON" else "Voice capture OFF",
                                Toast.LENGTH_SHORT,
                            ).show()
                    }

                    "org.bindx.chat.TEST_TTS_SPEAK" -> {
                        val text = intent.getStringExtra("text") ?: "BindX neural speech synthesis is operational."
                        val userPrompt = intent.getStringExtra("user_prompt")
                        val voice = intent.getStringExtra("voice") ?: intent.getStringExtra("modelId")
                        Log.i("SpokeChat", "Received TEST_TTS_SPEAK intent with text: $text, userPrompt: $userPrompt, voice: $voice")
                        // Optional voice prompt for the named model (e.g. "male" for LFM3), saved like the TTS options dialog does.
                        val voicePrompt = intent.getStringExtra("voice_prompt")
                        if (voice != null && voicePrompt != null) {
                            val ctx = this@MainActivity
                            org.bindx.runtime.common.ui.TtsOptionsPrefs.save(
                                ctx,
                                voice,
                                org.bindx.runtime.common.ui.TtsOptionsPrefs.load(ctx, voice).copy(voicePrompt = voicePrompt),
                            )
                        }
                        viewModel.postAssistantSpeech(text, userPrompt, voice)
                    }

                    "org.bindx.chat.TEST_VISION_TURN" -> {
                        val imagePath = intent.getStringExtra("image_path").orEmpty()
                        val prompt = intent.getStringExtra("prompt").orEmpty()
                        val newChat = intent.getBooleanExtra("new_chat", true)
                        if (intent.hasExtra("zoom_image") || intent.hasExtra("zoom_point") || intent.hasExtra("zoom_tile")) {
                            val cur = viewModel.toolSettings
                            val zoomBox = if (intent.hasExtra("zoom_image")) {
                                intent.getBooleanExtra("zoom_image", cur.zoomImage)
                            } else {
                                cur.zoomImage
                            }
                            val zoomPoint = if (intent.hasExtra("zoom_point")) {
                                intent.getBooleanExtra("zoom_point", cur.zoomPoint)
                            } else {
                                cur.zoomPoint
                            }
                            val zoomTile = if (intent.hasExtra("zoom_tile")) {
                                intent.getBooleanExtra("zoom_tile", cur.zoomTile)
                            } else {
                                cur.zoomTile
                            }
                            viewModel.updateToolSettings(
                                cur.copy(
                                    master = if (zoomBox || zoomPoint || zoomTile) true else cur.master,
                                    zoomImage = zoomBox,
                                    zoomPoint = zoomPoint,
                                    zoomTile = zoomTile,
                                ),
                            )
                        }
                        Log.i("SpokeChat", "Received TEST_VISION_TURN path=$imagePath newChat=$newChat")
                        viewModel.testVisionTurn(imagePath, prompt, newChat)
                    }
                }
            }
        }

    // Attachment & Permission Launchers
    private var cameraUri: Uri? = null

    private val openWorkspaceLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) {
                viewModel.resolveWorkspacePick(null)
                return@registerForActivityResult
            }
            viewModel.keepWorkspace(uri)
        }

    private val openDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            viewModel.handlePickedUri(uri)
        }

    private val pickImageLauncher =
        registerForActivityResult(ImageAttachmentPicker.contract()) { uris ->
            if (uris.isNotEmpty()) viewModel.handleImageUris(uris)
        }

    private val takePictureLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
            val uri = cameraUri
            cameraUri = null
            if (saved && uri != null) viewModel.handleImageUri(uri, fromCamera = true)
        }

    private val requestRecordAudioLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                viewModel.toggleDictation(hasMicPermission = true, requestPermission = {})
            } else {
                Toast.makeText(this, "Microphone permission required for speech dictation", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        handleNotificationIntent(intent)
        if (BuildConfig.DEBUG) {
            if (intent?.getBooleanExtra("EXTRA_DEBUG_MOCK_STORE", false) == true) {
                BindXClient.mockPlayStorePackage = "org.bindx.mockstore"
            }

            // Register test broadcast receiver
            val filter =
                IntentFilter().apply {
                    addAction("org.bindx.chat.TEST_VOICE_TURN")
                    addAction("org.bindx.chat.TEST_HUB_STT")
                    addAction("org.bindx.chat.TEST_PLATFORM_STT_FALLBACK")
                    addAction("org.bindx.chat.TEST_STREAM_FIXTURE")
                    addAction("org.bindx.chat.TEST_SPEECH_IN_FIXTURE")
                    addAction("org.bindx.chat.TEST_VOICE_CAPTURE")
                    addAction("org.bindx.chat.TEST_TTS_SPEAK")
                    addAction("org.bindx.chat.TEST_VISION_TURN")
                }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(this, testVoiceReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(testVoiceReceiver, filter)
            }
        }

        // Parking strip: Hub worker residency while Spoke is on screen (unloads happen between turns).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    viewModel.refreshResidentModalities()
                    delay(SPOKE_RESIDENCY_POLL_MS)
                }
            }
        }

        setContent {
            val isSystemDark = isSystemInDarkTheme()
            val activeTheme = ChatThemes.resolve(viewModel.selectedThemeId, isSystemDark)
            LaunchedEffect(activeTheme.isDark) {
                val barStyle = if (activeTheme.isDark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }
            SpokeChatTheme(isDark = activeTheme.isDark) {
                AppUpdateCheckPrompt()
                ChatScreen(
                    viewModel = viewModel,
                    activeTheme = activeTheme,
                    onAttachImageClick = {
                        leaveForCapture { pickImageLauncher.launch(ImageAttachmentPicker.MIME) }
                    },
                    onTakePhotoClick = { launchCamera() },
                    onAttachFileClick = {
                        leaveForCapture { openDocumentLauncher.launch(arrayOf("*/*")) }
                    },
                    onChooseWorkspace = {
                        leaveForCapture(onFailed = { viewModel.resolveWorkspacePick(null) }) {
                            openWorkspaceLauncher.launch(null)
                        }
                    },
                    onAttachVideoClick = {
                        leaveForCapture { openDocumentLauncher.launch(arrayOf("video/*")) }
                    },
                    onMicClick = {
                        viewModel.toggleDictation(
                            hasMicPermission =
                                ContextCompat.checkSelfPermission(
                                    this,
                                    Manifest.permission.RECORD_AUDIO,
                                ) == PackageManager.PERMISSION_GRANTED,
                            requestPermission = { requestRecordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        )
                    },
                    onOpenBindXApp = {
                        val launchIntent = packageManager.getLaunchIntentForPackage("org.bindx.runtime")
                        if (launchIntent != null) {
                            startActivity(launchIntent)
                        } else {
                            BindXClient.openInstallPage(this)
                        }
                    },
                    onInstallHubApp = {
                        val installIntent = BindXClient.buildRuntimeInstallIntent(SpokeChatRecipe.RECIPE)
                        try {
                            startActivity(installIntent)
                        } catch (_: Exception) {
                            BindXClient.openInstallPage(this)
                        }
                    },
                    onOpenModelManager = {
                        val launchIntent = packageManager.getLaunchIntentForPackage("org.bindx.manager")
                        if (launchIntent != null) {
                            startActivity(launchIntent)
                        } else {
                            val marketIntent = Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("market://details?id=org.bindx.manager"),
                            ).apply {
                                BindXClient.mockPlayStorePackage?.takeIf { it.isNotBlank() }?.let { setPackage(it) }
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            try {
                                startActivity(marketIntent)
                            } catch (_: Exception) {
                                startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://play.google.com/store/apps/details?id=org.bindx.manager"),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                    },
                )
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val isLiveTtsPlaying =
            viewModel.ttsPlaybackState == TtsPlaybackState.PLAYING &&
                viewModel.voiceCoordinator.audioAssistant?.isContinuousMode == true
        val direction =
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
                KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
                else -> return super.onKeyDown(keyCode, event)
            }
        if (!isLiveTtsPlaying) return super.onKeyDown(keyCode, event)

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_VOICE_CALL,
            direction,
            AudioManager.FLAG_SHOW_UI,
        )
        return true
    }

    private fun leaveForCapture(
        onFailed: () -> Unit = {},
        launch: () -> Unit,
    ) {
        viewModel.noteLeavingForCapture()
        try {
            launch()
        } catch (e: Exception) {
            viewModel.cancelLeavingForCapture()
            onFailed()
            Toast.makeText(this, "Could not open the picker", Toast.LENGTH_SHORT).show()
            Log.w("SpokeChat", "Picker launch failed: ${e.message}")
        }
    }

    private fun launchCamera() {
        viewModel.noteLeavingForCapture()
        try {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            file.createNewFile()
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            cameraUri = uri
            takePictureLauncher.launch(uri)
        } catch (e: Exception) {
            viewModel.cancelLeavingForCapture()
            cameraUri = null
            Toast.makeText(this, "Camera is not available", Toast.LENGTH_SHORT).show()
            Log.w("SpokeChat", "Camera launch failed: ${e.message}")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val sessionId = intent?.getStringExtra(
            org.bindx.chat.notifications.BackgroundTurnNotifier.EXTRA_OPEN_SESSION_ID,
        )?.takeIf { it.isNotBlank() } ?: return
        viewModel.loadSession(sessionId)
        org.bindx.chat.notifications.BackgroundTurnNotifier.cancelForSession(this, sessionId)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (!isChangingConfigurations) {
            viewModel.onPause()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            viewModel.onStop()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (BuildConfig.DEBUG) {
            try {
                unregisterReceiver(testVoiceReceiver)
            } catch (_: Exception) {
            }
        }
    }
}
