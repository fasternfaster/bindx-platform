package org.bindx.manager

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bindx.manager.cloud.EndpointLivenessChecker
import org.bindx.manager.cloud.KeyStoreVault
import org.bindx.manager.cloud.SearchProviderRepository
import org.bindx.manager.cloud.WebApiRepository
import org.bindx.manager.server.LocalApiClientStore
import org.bindx.manager.ui.components.playground.PlaygroundChatMessage

class ModelManagerApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val vault by lazy { KeyStoreVault(this) }
    val webApiRepo by lazy { WebApiRepository(this, vault) }
    val searchProviderRepo by lazy { SearchProviderRepository(this, vault) }
    val localApiClientStore by lazy { LocalApiClientStore(this) }
    val livenessChecker by lazy { EndpointLivenessChecker(webApiRepo, vault, this) }
    val playgroundChatMessages = mutableStateListOf<PlaygroundChatMessage>()
    val playgroundVisionMessages = mutableStateListOf<PlaygroundChatMessage>()

    fun clearPlaygroundChat() {
        playgroundChatMessages.clear()
        playgroundVisionMessages.clear()
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            delay(150L)
            webApiRepo.endpoints.value.map { ep ->
                async { runCatching { livenessChecker.getOrCheckLiveness(ep) } }
            }.awaitAll()
        }
    }
}
