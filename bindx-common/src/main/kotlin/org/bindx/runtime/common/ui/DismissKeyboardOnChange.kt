package org.bindx.runtime.common.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

internal fun shouldDismissKeyboardOnTransition(initialized: Boolean): Boolean = initialized

/**
 * Hides the on-screen keyboard and clears text focus whenever any of [keys] changes after initial
 * composition (`SPOKE-23`).
 */
@Composable
fun DismissKeyboardOnChange(vararg keys: Any?) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var initialized by remember { mutableStateOf(false) }

    LaunchedEffect(*keys) {
        if (shouldDismissKeyboardOnTransition(initialized)) {
            keyboardController?.hide()
            focusManager.clearFocus(force = true)
        } else {
            initialized = true
        }
    }
}
