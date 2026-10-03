package org.bindx.notes

import android.content.ServiceConnection
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.core.Modality

class MainActivity : ComponentActivity() {

    private var hubClient by mutableStateOf<BindXClient?>(null)
    private var serviceConnection: ServiceConnection? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (BindXClient.isInstalled(this)) {
            serviceConnection = BindXClient.connect(
                context = this,
                requestedModalities = setOf(Modality.TEXT_LLM),
                onReady = { client -> hubClient = client },
                onError = { /* Handle disconnect */ },
            )
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212),
                ) {
                    NotesScreen(hubClient)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceConnection?.let { unbindService(it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesScreen(hubClient: BindXClient?) {
    val coroutineScope = rememberCoroutineScope()
    var noteContent by remember {
        mutableStateOf(
            """# Team Strategy Sync (CONFIDENTIAL)

Meeting Notes:
- Alice presented the new on-device AI architecture.
- Decoupling the daemon from the network manager ensures verified data isolation.
- Bob raised concerns about memory pressure on lower-end devices.
- Need to finalize the developer SDK contracts and publish to Maven Central.
- Target release date is scheduled for Q4.
""",
        )
    }

    var isProcessing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }

    fun runAiAction(actionPrompt: String, modality: String = Modality.TEXT_LLM) {
        if (hubClient == null) {
            statusMessage = "BindX daemon not connected."
            return
        }

        isProcessing = true
        statusMessage = "Processing locally on-device..."
        coroutineScope.launch {
            try {
                var generatedOutput = ""
                hubClient.prompt(
                    text = "$actionPrompt:\n\n$noteContent",
                    modality = modality,
                ).collect { token ->
                    generatedOutput += token
                }
                noteContent += "\n\n---\n### AI Output ($actionPrompt):\n$generatedOutput"
                statusMessage = "Complete!"
            } catch (e: Exception) {
                statusMessage = "Error: ${e.localizedMessage}"
            } finally {
                isProcessing = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Smart Notes", fontWeight = FontWeight.Bold, color = Color.White)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Security,
                                contentDescription = null,
                                tint = Color(0xFF00E676),
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                "100% Offline Ã¢â‚¬Â¢ Zero Internet Permission",
                                fontSize = 11.sp,
                                color = Color(0xFF00E676),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1E1E1E)),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
        ) {
            // Action Chips Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionChip(
                    label = "Summarize",
                    icon = Icons.Default.AutoAwesome,
                    enabled = !isProcessing && hubClient != null,
                ) {
                    runAiAction("Provide a concise executive summary")
                }

                ActionChip(
                    label = "Action Items",
                    icon = Icons.Default.CheckCircle,
                    enabled = !isProcessing && hubClient != null,
                ) {
                    runAiAction("Extract all actionable tasks and owners")
                }

                ActionChip(
                    label = "Audio (STT)",
                    icon = Icons.Default.Mic,
                    enabled = !isProcessing && hubClient != null,
                ) {
                    runAiAction("Transcribe recent voice note", Modality.STT)
                }
            }

            if (isProcessing) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF00E676),
                )
            }

            if (statusMessage.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(statusMessage, fontSize = 11.sp, color = Color(0xFFAAAAAA))
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Note Text Editor
            OutlinedTextField(
                value = noteContent,
                onValueChange = { noteContent = it },
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                shape = RoundedCornerShape(8.dp),
            )
        }
    }
}

@Composable
fun ActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color(0xFF2C2C2C),
            contentColor = Color(0xFF00E676),
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(label, fontSize = 12.sp)
    }
}
