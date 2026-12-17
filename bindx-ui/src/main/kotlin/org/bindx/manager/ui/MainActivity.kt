package org.bindx.manager.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.client.BindXClient
import org.bindx.manager.ModelManagerApp
import org.bindx.runtime.common.ui.AppUpdateCheckPrompt
import org.bindx.manager.downloader.DownloadControl
import org.bindx.manager.downloader.DownloadStatusNotifier
import org.bindx.manager.downloader.ModelDownloadWorker
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.ui.data.CatalogConfig
import org.bindx.manager.ui.data.ModelCatalog
import org.bindx.manager.ui.model.CatalogModel
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private val isRecipeModeState = mutableStateOf(false)
    private val isDownloadModeState = mutableStateOf(false)
    private val callingAppState = mutableStateOf("Spoke App")
    private val purposeState = mutableStateOf("On-device neural inference")
    private val suggestedModelState = mutableStateOf("")
    private val modalityState = mutableStateOf("TEXT_LLM")
    private val packagePayloadState = mutableStateOf<String?>(null)
    private val wishlistPayloadState = mutableStateOf<String?>(null)
    private val openModelIdState = mutableStateOf<String?>(null)
    private val openModelShaState = mutableStateOf<String?>(null)
    private val openModelFileState = mutableStateOf<String?>(null)
    private val openDownloadsNonceState = mutableStateOf(0)
    private val openLocalApiServerNonceState = mutableStateOf(0)
    private val triggerUpdateFromNotifState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val app = application as ModelManagerApp
        // Curated catalog config (assets JSON). A malformed file is shown as an error on the Catalog tab, not hidden.
        var catalogError: String? = null
        val catalogConfig = try {
            ModelCatalog.load(this)
        } catch (e: Exception) {
            Log.e("ModelCatalog", "Catalog config failed to load", e)
            catalogError = e.message ?: e.javaClass.simpleName
            null
        }

        handleOAuthRedirect(intent)
        extractIntent(intent, catalogConfig)
        readOpenModel(intent)
        triggerUpdateFromNotifState.value =
            intent?.getBooleanExtra(org.bindx.manager.service.ManagerUpdateNotifier.EXTRA_TRIGGER_UPDATE, false) == true

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212),
                ) {
                    AppUpdateCheckPrompt(ignoreSnooze = triggerUpdateFromNotifState.value)
                    val payloadModel = packagePayloadState.value?.let { ModelCatalog.parsePackagePayload(it) }
                    val catalogList = catalogConfig?.models.orEmpty()
                    val effectiveCatalog = if (payloadModel != null && catalogList.none { it.id == payloadModel.id }) {
                        listOf(payloadModel) + catalogList
                    } else {
                        catalogList
                    }

                    ManagerDashboard(
                        app = app,
                        catalog = effectiveCatalog,
                        catalogConfig = catalogConfig,
                        catalogError = catalogError,
                        isRecipeMode = isRecipeModeState.value,
                        isDownloadMode = isDownloadModeState.value,
                        recipeCallingApp = callingAppState.value,
                        recipePurpose = purposeState.value,
                        recipeSuggestedModel = suggestedModelState.value,
                        recipeModality = modalityState.value,
                        wishlistPayload = wishlistPayloadState.value,
                        onFulfillComplete = {
                            isRecipeModeState.value = false
                            wishlistPayloadState.value = null
                            setResult(Activity.RESULT_OK)
                            finish()
                        },
                        onDismissDownload = {
                            isDownloadModeState.value = false
                            if (isRecipeModeState.value) {
                                isRecipeModeState.value = false
                                wishlistPayloadState.value = null
                                finish()
                            }
                        },
                        onDownload = { model, treeUri ->
                            startDownload(model, treeUri)
                        },
                        pendingModelId = openModelIdState.value,
                        pendingModelSha = openModelShaState.value,
                        pendingModelFile = openModelFileState.value,
                        openDownloadsNonce = openDownloadsNonceState.value,
                        onOpenDownloadsHandled = {
                            intent?.removeExtra(DownloadStatusNotifier.EXTRA_OPEN_DOWNLOADS)
                        },
                        openLocalApiServerNonce = openLocalApiServerNonceState.value,
                        onOpenLocalApiServerHandled = {
                            intent?.removeExtra(org.bindx.manager.server.LocalApiServerService.EXTRA_OPEN_LOCAL_API_SERVER)
                        },
                        onPendingModelHandled = {
                            openModelIdState.value = null
                            openModelShaState.value = null
                            openModelFileState.value = null
                            intent?.removeExtra(DownloadStatusNotifier.EXTRA_OPEN_MODEL_ID)
                            intent?.removeExtra(BindXClient.EXTRA_MODEL_SHA256)
                            intent?.removeExtra(BindXClient.EXTRA_MODEL_FILE)
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val catalogConfig = try {
            ModelCatalog.load(this)
        } catch (_: Exception) {
            null
        }
        handleOAuthRedirect(intent)
        extractIntent(intent, catalogConfig)
        readOpenModel(intent)
        triggerUpdateFromNotifState.value =
            intent?.getBooleanExtra(org.bindx.manager.service.ManagerUpdateNotifier.EXTRA_TRIGGER_UPDATE, false) == true
    }

    private fun readOpenModel(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(org.bindx.manager.server.LocalApiServerService.EXTRA_OPEN_LOCAL_API_SERVER, false)) {
            openLocalApiServerNonceState.value += 1
        }
        if (intent.getBooleanExtra(DownloadStatusNotifier.EXTRA_OPEN_DOWNLOADS, false)) {
            openDownloadsNonceState.value += 1
        }
        val hasId = intent.hasExtra(DownloadStatusNotifier.EXTRA_OPEN_MODEL_ID)
        val hasSha = intent.hasExtra(BindXClient.EXTRA_MODEL_SHA256)
        val hasFile = intent.hasExtra(BindXClient.EXTRA_MODEL_FILE)
        if (!hasId && !hasSha && !hasFile) return
        openModelIdState.value = intent.getStringExtra(DownloadStatusNotifier.EXTRA_OPEN_MODEL_ID)?.takeIf { it.isNotBlank() }
        openModelShaState.value = intent.getStringExtra(BindXClient.EXTRA_MODEL_SHA256)?.takeIf { it.isNotBlank() }
        openModelFileState.value = intent.getStringExtra(BindXClient.EXTRA_MODEL_FILE)?.takeIf { it.isNotBlank() }
    }

    private fun handleOAuthRedirect(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "bindx" && uri.host == "oauth" && uri.path?.startsWith("/huggingface") == true) {
            val code = uri.getQueryParameter("code")
            if (!code.isNullOrBlank()) {
                val app = application as ModelManagerApp
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                    val result = org.bindx.manager.auth.HuggingFaceOAuthClient.exchangeCodeForToken(code)
                    result.onSuccess { token ->
                        app.vault.storeHfToken(token)
                        Toast.makeText(this@MainActivity, "Hugging Face account connected!", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(this@MainActivity, "HF Auth Failed: " + err.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun extractIntent(intent: Intent?, catalogConfig: CatalogConfig?) {
        val action = intent?.action
        val isRecipe = action == "org.bindx.manager.action.FULFILL_RECIPE"
        val isDownload = action == "org.bindx.manager.action.DOWNLOAD_MODEL"
        isRecipeModeState.value = isRecipe
        isDownloadModeState.value = isDownload
        callingAppState.value = intent?.getStringExtra("EXTRA_CALLING_APP_NAME")
            ?: intent?.getStringExtra("EXTRA_CALLING_APP")
            ?: if (isRecipe) {
                "Spoke App"
            } else if (isDownload) {
                "BindX Service"
            } else {
                "BindX"
            }
        val rawWishlistPayload = intent?.getStringExtra(org.bindx.client.BindXClient.EXTRA_WISHLIST_PAYLOAD)
        suggestedModelState.value = intent?.getStringExtra("EXTRA_MODEL_ID")
            ?: intent?.getStringExtra("model_id")
            ?: intent?.getStringExtra("EXTRA_SUGGESTED_MODEL")
            ?: (if (isRecipe && rawWishlistPayload.isNullOrBlank()) catalogConfig?.recipeDefaultModelId.orEmpty() else "")
        purposeState.value = intent?.getStringExtra("EXTRA_PURPOSE")
            ?: if (isDownload) "Direct model download" else "On-device neural inference"
        modalityState.value = intent?.getStringExtra("EXTRA_RECIPE_MODALITY")
            ?: intent?.getStringExtra("EXTRA_MODALITY")
            ?: "TEXT_LLM"
        packagePayloadState.value = intent?.getStringExtra("EXTRA_PACKAGE_PAYLOAD")
        wishlistPayloadState.value = rawWishlistPayload
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) {
            isRecipeModeState.value = false
            wishlistPayloadState.value = null
        }
    }

    private fun startDownload(
        model: CatalogModel,
        treeUri: Uri,
    ) {
        val sidecarJson = org.bindx.manager.downloader.downloadSidecarJson(model)

        val app = application as ModelManagerApp
        val hfToken = app.vault.getHfToken()

        val inputDataBuilder =
            androidx.work.Data.Builder()
                .putString(ModelDownloadWorker.KEY_MODEL_ID, model.id)
                .putString(ModelDownloadWorker.KEY_DISPLAY_NAME, model.name)
                .putString(ModelDownloadWorker.KEY_SAF_URI, treeUri.toString())
                .putString(ModelDownloadWorker.KEY_SIDECAR_JSON, sidecarJson)
        if (!hfToken.isNullOrBlank()) {
            inputDataBuilder.putString(ModelDownloadWorker.KEY_AUTH_TOKEN, hfToken)
        }
        val expectedBytes = HubSearch.exactDownloadBytes(model)
        if (expectedBytes > 0L) {
            inputDataBuilder.putLong(ModelDownloadWorker.KEY_EXPECTED_BYTES, expectedBytes)
        }

        if (model.isPackage) {
            val packageFilesArray = packageEntries(model, expectedBytes)
            inputDataBuilder.putString(ModelDownloadWorker.KEY_PACKAGE_FILES_JSON, packageFilesArray.toString())
            inputDataBuilder.putString(ModelDownloadWorker.KEY_TARGET_DIR_NAME, model.id)
            if (!model.manifestJson.isNullOrBlank()) {
                inputDataBuilder.putString(ModelDownloadWorker.KEY_MANIFEST_JSON, model.manifestJson)
            }
            if (model.keepExistingManifest) {
                inputDataBuilder.putBoolean(ModelDownloadWorker.KEY_KEEP_MANIFEST, true)
            }
            if (model.downloadUrl.isNotBlank()) {
                inputDataBuilder.putString(ModelDownloadWorker.KEY_MODEL_URL, model.downloadUrl)
            }
        } else {
            inputDataBuilder.putString(ModelDownloadWorker.KEY_MODEL_URL, model.downloadUrl)
        }

        val request =
            OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(inputDataBuilder.build())
                .addTag("model_download")
                .addTag(model.id)
                .build()

        // A resume must not clear the pause flag before the previous worker stops, or that stop deletes the partial.
        DownloadControl.requestPause(model.id)
        DownloadControl.forgetPaused(this, model.id)
        val wm = WorkManager.getInstance(this)
        lifecycleScope.launch {
            val finished = try {
                awaitStopped(wm, model.id)
            } catch (_: Exception) {
                true
            }
            if (finished) DownloadControl.clear(model.id)
            wm.enqueue(request)
        }
        Toast.makeText(this, "Started download for ${model.name}. Check notification shade for progress.", Toast.LENGTH_LONG).show()
    }

    private suspend fun awaitStopped(wm: WorkManager, modelId: String): Boolean {
        val live = withContext(Dispatchers.IO) {
            wm.getWorkInfosByTag(modelId).get().any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        }
        if (!live) return true
        wm.cancelAllWorkByTag(modelId)
        return withTimeoutOrNull(15_000) {
            wm.getWorkInfosByTagFlow(modelId).first { infos ->
                infos.none { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
            }
        } != null
    }
}

private fun packageEntries(model: CatalogModel, weightBytes: Long): JSONArray {
    val array = JSONArray()
    val weightLeaf = model.downloadUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val listed = model.packageFiles.any { file ->
        file.downloadUrl == model.downloadUrl ||
            file.path.substringAfterLast('/').substringAfterLast('\\') == weightLeaf
    }
    if (!listed && isWeightFile(weightLeaf)) {
        array.put(
            JSONObject().apply {
                put("path", weightLeaf)
                put("url", model.downloadUrl)
                if (weightBytes > 0L) put("size_bytes", weightBytes)
            },
        )
    }
    for (file in model.packageFiles) {
        if (!file.isCompatibleWith()) continue
        array.put(
            JSONObject().apply {
                put("path", file.path)
                put("url", file.downloadUrl)
                if (file.sizeBytes > 0L) put("size_bytes", file.sizeBytes)
            },
        )
    }
    return array
}

private fun isWeightFile(name: String): Boolean {
    val leaf = name.lowercase()
    return leaf.endsWith(".gguf") || leaf.endsWith(".bin") || leaf.endsWith(".onnx") ||
        leaf.endsWith(".safetensors") || leaf.endsWith(".litertlm") || leaf.endsWith(".tflite")
}
