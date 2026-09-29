package org.bindx.runtime.ui.apps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.data.db.AuthorizedApp

@Composable
fun AppItemRow(app: AuthorizedApp, onRevoke: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF262626)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(app.appName, fontWeight = FontWeight.SemiBold, color = Color.White)
                Text(app.packageName, fontSize = 11.sp, color = Color(0xFFAAAAAA))
                Text("Tokens used today: ${app.tokensUsedToday}", fontSize = 11.sp, color = Color(0xFF00E676))
            }
            TextButton(onClick = onRevoke) {
                Text("Revoke", color = Color(0xFFFF5252))
            }
        }
    }
}
