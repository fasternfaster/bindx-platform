package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.CommonKnobHeaderRow

/** Plain-English knob title + short help; optional gray technical alias (Advanced only). */
@Composable
internal fun TuningKnobLabel(
    title: String,
    valueText: String,
    help: String,
    technicalAlias: String? = null,
    onValueClick: (() -> Unit)? = null,
) = CommonKnobHeaderRow(
    title = title,
    valueText = valueText,
    help = help,
    technicalAlias = technicalAlias,
    onValueClick = onValueClick,
)

/**
 * Per-dial **Important!** Hub lock (IMG-01.2.3). When checked, Hub value always wins over app request;
 * client may still be told via InferenceAck.
 */
@Composable
internal fun ImportantLockRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = Color(0xFFFFAB40),
                uncheckedColor = Color(0xFF666666),
                checkmarkColor = Color.Black,
            ),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Column {
            Text(
                "Important!",
                color = Color(0xFFFFAB40),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            )
            Text(
                "Hub value always wins; app is notified if asked differs",
                color = Color.Gray,
                fontSize = 10.sp,
                lineHeight = 12.sp,
            )
        }
    }
}
