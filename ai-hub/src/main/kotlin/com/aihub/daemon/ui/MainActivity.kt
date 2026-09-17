package com.aihub.daemon.ui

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
import com.aihub.daemon.AiHubApplication
import com.aihub.daemon.ui.dashboard.HubDashboard

class MainActivity : ComponentActivity() {

    private var requestedModalityState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedModalityState.value = intent?.getStringExtra("EXTRA_MODALITY")

        val app = application as AiHubApplication

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212)
                ) {
                    HubDashboard(
                        app = app,
                        isManagerInstalled = isAppInstalled("com.aihub.manager"),
                        requestedModality = requestedModalityState.value,
                        onClearRequestedModality = { requestedModalityState.value = null },
                        onOpenManager = { openApp("com.aihub.manager") }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedModalityState.value = intent.getStringExtra("EXTRA_MODALITY")
    }

    private fun isAppInstalled(packageName: String): Boolean {
        return try {
            packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun openApp(packageName: String) {
        try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) startActivity(intent)
        } catch (_: Exception) {}
    }
}
