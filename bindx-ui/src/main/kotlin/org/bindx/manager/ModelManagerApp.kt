package org.bindx.manager

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import org.bindx.manager.cloud.EndpointLivenessChecker
import org.bindx.manager.cloud.KeyStoreVault
import org.bindx.manager.cloud.WebApiRepository
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage

class ModelManagerApp : Application() {
    val vault by lazy { KeyStoreVault(this) }
    val webApiRepo by lazy { WebApiRepository(this, vault) }
    val livenessChecker by lazy { EndpointLivenessChecker(webApiRepo, vault, this) }
    val playgroundChatMessages = mutableStateListOf<PlaygroundChatMessage>()
    val playgroundVisionMessages = mutableStateListOf<PlaygroundChatMessage>()

    fun clearPlaygroundChat() {
        playgroundChatMessages.clear()
        playgroundVisionMessages.clear()
    }

    override fun onCreate() {
        super.onCreate()
    }
}
