package org.bindx.manager.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.auth.HuggingFaceOAuthClient

/**
 * Interactive Dialog to connect Hugging Face account via OAuth 2.1 (PKCE)
 * or enter a fine-grained personal access token manually.
 */
@Composable
fun HuggingFaceAuthDialog(
    modelName: String = "",
    repoId: String = "",
    onDismiss: () -> Unit,
    onTokenUpdated: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as? ModelManagerApp
    val vault = app?.vault

    var tokenInput by remember { mutableStateOf(vault?.getHfToken() ?: "") }
    var saveSuccess by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Key,
                    contentDescription = null,
                    tint = Color(0xFFFFB74D),
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Hugging Face Authentication",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (modelName.isNotBlank()) {
                    Text(
                        text = "Model '$modelName' is gated. Paste a Hugging Face access token to download it.",
                        fontSize = 12.sp,
                        color = Color(0xFFCBD5E1),
                        lineHeight = 17.sp,
                    )
                } else {
                    Text(
                        text = "Paste a Hugging Face access token to download gated or private models.",
                        fontSize = 12.sp,
                        color = Color(0xFFCBD5E1),
                    )
                }

                if (HuggingFaceOAuthClient.CLIENT_ID.isNotBlank()) {
                    Button(
                        onClick = {
                            HuggingFaceOAuthClient.startOAuthFlow(context)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD21E), contentColor = Color.Black),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text("🤗 Sign in with Hugging Face", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                OutlinedButton(
                    onClick = {
                        val tokens = Uri.parse("https://huggingface.co/settings/tokens")
                        context.startActivity(Intent(Intent.ACTION_VIEW, tokens))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFFD21E)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.OpenInBrowser,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create a token on Hugging Face", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }

                // License acceptance shortcut if a specific gated repo is active
                if (repoId.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            HuggingFaceOAuthClient.openLicenseAgreement(context, repoId)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF80D8FF)),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.OpenInBrowser,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Accept Model License on HF ↗",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = {
                        tokenInput = it
                        saveSuccess = false
                    },
                    label = { Text("Access Token (hf_...)") },
                    placeholder = { Text("hf_xxxxxxxxxxxxxxxxxxxx") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        onClick = {
                            val trimmed = tokenInput.trim()
                            if (trimmed.isNotBlank()) {
                                vault?.storeHfToken(trimmed)
                                saveSuccess = true
                                onTokenUpdated()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB74D), contentColor = Color.Black),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text("Save Token", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }

                if (saveSuccess) {
                    Text(
                        text = "✓ Token securely saved in Keystore Vault",
                        color = Color(0xFF00E676),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                } else if (vault?.hasHfToken() == true) {
                    Text(
                        text = "● Active token configured in Keystore",
                        color = Color(0xFF81C784),
                        fontSize = 11.sp,
                    )
                }
            }
        },
        confirmButton = {
            if (vault?.hasHfToken() == true) {
                TextButton(
                    onClick = {
                        vault.removeHfToken()
                        tokenInput = ""
                        saveSuccess = false
                        onTokenUpdated()
                    },
                ) {
                    Text("Clear Token", color = Color(0xFFFF5252))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFF90A4AE))
            }
        },
        containerColor = Color(0xFF1E293B),
    )
}
