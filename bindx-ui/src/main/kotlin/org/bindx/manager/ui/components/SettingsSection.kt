package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.auth.HuggingFaceOAuthClient
import org.bindx.runtime.common.ui.BindXAboutCard
import org.bindx.runtime.common.ui.CompactSwitch

const val SHOW_ACCESS_PREVIEW_PREF = "show_access_preview"

@Composable
fun AccessPreviewSetting(
    visible: Boolean,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    if (!visible) return
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Access preview", fontWeight = FontWeight.Medium, color = Color.White, fontSize = 13.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Shows sign-in, license, and granted on a model page. Turn this off to see the page without them.",
                    fontSize = 11.sp,
                    color = Color(0xFFAAAAAA),
                )
            }
            CompactSwitch(checked = enabled, onCheckedChange = onEnabledChange)
        }
    }
}

@Composable
fun SettingsSection(
    app: ModelManagerApp,
    expandLocalApiServerNonce: Int = 0,
    onNavigateToApiTab: () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Local & LAN OpenAI-Compatible API Server Card (SEC-08)
        LocalApiServerCard(
            app = app,
            expandNonce = expandLocalApiServerNonce,
        )

        // Web API Endpoint Configuration Card (AST-05.10.1)
        WebApiSettingsCard(
            app = app,
            onNavigateToApiTab = onNavigateToApiTab,
        )

        SearchProvidersSettingsCard(app = app)

        HuggingFaceAccountCard(app = app)

        BindXAboutCard()
    }
}

@Composable
private fun HuggingFaceAccountCard(app: ModelManagerApp) {
    val context = LocalContext.current
    val hfRevision by app.vault.hfTokenRevision.collectAsState()
    val isSignedIn = remember(hfRevision) { app.vault.hasHfToken() }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                "Hugging Face",
                fontWeight = FontWeight.Medium,
                color = Color.White,
                fontSize = 14.sp,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                if (isSignedIn) {
                    "Signed in — saved in hardware Keystore for gated model downloads"
                } else {
                    "Sign in with Hugging Face to download gated or private models."
                },
                fontSize = 11.sp,
                color = if (isSignedIn) Color(0xFF00E676) else Color(0xFFAAAAAA),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isSignedIn) {
                    if (HuggingFaceOAuthClient.CLIENT_ID.isNotBlank()) {
                        Button(
                            onClick = { HuggingFaceOAuthClient.startOAuthFlow(context) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF00B0FF),
                                contentColor = Color.Black,
                            ),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text("Sign in with Hugging Face", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    if (HuggingFaceOAuthClient.CLIENT_ID.isNotBlank()) {
                        OutlinedButton(
                            onClick = { HuggingFaceOAuthClient.startOAuthFlow(context) },
                            border = BorderStroke(1.dp, Color(0xFF333333)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text("Reconnect", fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = { app.vault.removeHfToken() },
                        border = BorderStroke(1.dp, Color(0xFF333333)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF5252)),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("Sign out", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
