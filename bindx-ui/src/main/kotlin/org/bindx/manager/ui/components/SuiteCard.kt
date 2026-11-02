package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.bindx.manager.ui.data.CatalogSuite
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.common.ui.sizeTextToBytes

/** Total of the suite's catalog sizes, e.g. "~2.53 GB". */
internal fun suiteTotalText(models: List<CatalogModel>): String {
    val bytes = models.sumOf { sizeTextToBytes(it.sizeText) }
    val gb = bytes / (1L shl 30).toDouble()
    return if (gb >= 1.0) String.format(Locale.US, "~%.2f GB", gb) else String.format(Locale.US, "~%d MB", bytes shr 20)
}

/** Model bundle offer; badge, title and models come from the catalog config (assets JSON). */
@Composable
fun SuiteCard(
    suite: CatalogSuite,
    onDownload: (CatalogModel) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1F1735)),
        border = BorderStroke(1.dp, Color(0xFFB388FF)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFFB388FF).copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, Color(0xFFB388FF).copy(alpha = 0.6f)),
                ) {
                    Text(
                        suite.badge,
                        color = Color(0xFFD1C4E9),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Text("Total: ${suiteTotalText(suite.models)}", color = Color(0xFFB388FF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(suite.title, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            Spacer(modifier = Modifier.height(10.dp))

            suite.models.forEach { m ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text("\u2022", color = Color(0xFFB388FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            m.name,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = m.taskColor.copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, m.taskColor.copy(alpha = 0.5f)),
                        ) {
                            Text(m.taskTag, color = m.taskColor, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                        }
                    }
                    Text(m.sizeText, color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                suite.models.forEach { model ->
                    Button(
                        onClick = { onDownload(model) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB388FF).copy(alpha = 0.2f)),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(4.dp),
                    ) {
                        Text(model.name, fontSize = 9.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
