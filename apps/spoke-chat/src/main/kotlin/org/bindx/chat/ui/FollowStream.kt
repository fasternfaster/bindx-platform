package org.bindx.chat.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import org.bindx.runtime.common.ui.chat.pinFollowGrowth as commonPinFollowGrowth

typealias FollowStream = org.bindx.runtime.common.ui.chat.FollowStream

fun Modifier.pinFollowGrowth(
    scrollState: ScrollState,
    following: State<Boolean>,
    previousMaxPx: IntArray,
): Modifier = this.commonPinFollowGrowth(scrollState, following, previousMaxPx)
