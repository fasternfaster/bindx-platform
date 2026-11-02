package org.bindx.runtime.common.ui.statuschrome

/**
 * Lifecycle states for Spoke / Hub model-status chrome (IPC-01.2 / IPC-01.9 preview codes).
 * Shared by Spoke, Manager and the service status chrome.
 */
enum class ModelChromeStatus(val displayName: String) {
    IDLE("IDLE"),
    LOADING_WEIGHTS("LOADING_WEIGHTS"),
    COMPILING_SHADERS("COMPILING_SHADERS"),
    WARMING_UP("WARMING_UP"),
    GENERATING("GENERATING"),
    UNLOADING("UNLOADING"),
    SWAPPING("SWAPPING"),
}

