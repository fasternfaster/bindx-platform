package org.bindx.chat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.bindx.runtime.common.ui.chat.ContextSpeedometerGauge as SharedContextSpeedometerGauge

@Composable
fun ContextSpeedometerGauge(
    usedTokens: Int,
    maxContextTokens: Int = 2048,
    modelName: String = "Assistant",
    onCompressContext: () -> Unit,
    onOpenDetails: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    SharedContextSpeedometerGauge(
        usedTokens = usedTokens,
        maxContextTokens = maxContextTokens,
        modelName = modelName,
        onCompressContext = onCompressContext,
        actionLabel = "Compress Context Now",
        onOpenDetails = onOpenDetails,
        modifier = modifier,
    )
}
