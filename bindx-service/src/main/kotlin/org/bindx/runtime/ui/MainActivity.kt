package org.bindx.runtime.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.ui.dashboard.HubDashboard

class MainActivity : ComponentActivity() {
    private var requestedModalityState = mutableStateOf<String?>(null)
    private var tuneModelIdState = mutableStateOf<String?>(null)
    private var tuneFocusState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedModalityState.value = intent?.getStringExtra("EXTRA_MODALITY")
        readTuneRequest(intent)

        val app = application as BindXApplication

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212),
                ) {
                    HubDashboard(
                        app = app,
                        isManagerInstalled = isAppInstalled("org.bindx.manager"),
                        requestedModality = requestedModalityState.value,
                        onClearRequestedModality = { requestedModalityState.value = null },
                        requestedTuneModelId = tuneModelIdState.value,
                        requestedTuneFocus = tuneFocusState.value,
                        onClearRequestedTune = {
                            tuneModelIdState.value = null
                            tuneFocusState.value = null
                        },
                        onOpenManager = { openApp("org.bindx.manager") },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedModalityState.value = intent.getStringExtra("EXTRA_MODALITY")
        readTuneRequest(intent)
    }

    private fun readTuneRequest(intent: Intent?) {
        val modelId = intent?.getStringExtra(org.bindx.client.BindXClient.EXTRA_TUNE_MODEL_ID) ?: return
        tuneModelIdState.value = modelId
        tuneFocusState.value = intent.getStringExtra(org.bindx.client.BindXClient.EXTRA_TUNE_FOCUS)
    }

    private fun isAppInstalled(packageName: String): Boolean = try {
        packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun openApp(packageName: String) {
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) startActivity(intent)
        } catch (_: Exception) {
        }
    }
}
