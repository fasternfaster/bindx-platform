package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Checkbox list for Re-run Selected. Not-installed candidates are greyed out with the reason. */
@Composable
fun BenchmarkRerunSelectedDialog(
    candidates: List<BenchmarkCandidate>,
    onDismiss: () -> Unit,
    onRun: (Set<String>) -> Unit,
) {
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val runCount = BenchmarkRerunSelection.toRun(candidates, chosen).size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Re-run Selected") },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("Only ticked models re-run. All others keep their results.", fontSize = 12.sp, color = Color.Gray)
                Spacer(modifier = Modifier.height(8.dp))
                candidates.forEach { c ->
                    val reason = BenchmarkRerunSelection.disabledReason(c)
                    val enabled = reason == null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = enabled) { chosen = BenchmarkRerunSelection.toggle(chosen, c) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = enabled && c.uniqueKey in chosen,
                            onCheckedChange = { chosen = BenchmarkRerunSelection.toggle(chosen, c) },
                            enabled = enabled,
                        )
                        Column {
                            Text(c.displayLabel, fontSize = 13.sp, color = if (enabled) Color.Unspecified else Color.Gray)
                            if (reason != null) Text(reason, fontSize = 11.sp, color = Color.Gray)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRun(chosen) }, enabled = runCount > 0) { Text("Re-run $runCount") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
