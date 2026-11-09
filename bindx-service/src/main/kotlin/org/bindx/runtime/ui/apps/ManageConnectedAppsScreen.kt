package org.bindx.runtime.ui.apps

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.lazyScrollPositionIndicator
import org.bindx.runtime.data.db.AuthorizedApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageConnectedAppsScreen(
    apps: List<AuthorizedApp>,
    onBack: () -> Unit,
    onManageApp: (AuthorizedApp) -> Unit,
    onRevokeApp: (AuthorizedApp) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Manage Connected Apps", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 18.sp)
                        Text(
                            "${apps.size} application${if (apps.size == 1) "" else "s"} integrated with on-device AI",
                            fontSize = 11.sp,
                            color = Color(0xFF80D8FF),
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF141A22)),
            )
        },
        containerColor = Color(0xFF0F141C),
    ) { padding ->
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .lazyScrollPositionIndicator(listState)
                    .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp),
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1B232E)),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF2C3847)),
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(24.dp))
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            "Control which applications have access to on-device LLM, Vision, TTS, and STT inference engines. You retain full authority to block apps, set token quotas, or allow cloud fallback.",
                            fontSize = 12.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }

            if (apps.isEmpty()) {
                item {
                    Text(
                        "No applications connected yet.",
                        color = Color.Gray,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                items(apps) { appItem ->
                    ConnectedAppCard(
                        appItem = appItem,
                        onManageApp = onManageApp,
                        onRevokeApp = onRevokeApp,
                        showEmptyModalitiesPlaceholder = false,
                    )
                }
            }
        }
    }
}
