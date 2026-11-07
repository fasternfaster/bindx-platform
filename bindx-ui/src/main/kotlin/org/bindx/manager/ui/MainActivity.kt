package org.bindx.manager.ui

import kotlinx.coroutines.launch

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
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.downloader.ModelDownloadWorker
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

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212),
                ) {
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
                        onFulfillComplete = {
                            setResult(Activity.RESULT_OK)
                            finish()
                        },
                        onDismissDownload = {
                            isDownloadModeState.value = false
                            if (isRecipeModeState.value) {
                                finish()
                            }
                        },
                        onDownload = { model, treeUri ->
                            startDownload(model, treeUri)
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
        suggestedModelState.value = intent?.getStringExtra("EXTRA_MODEL_ID")
            ?: intent?.getStringExtra("model_id")
            ?: intent?.getStringExtra("EXTRA_SUGGESTED_MODEL")
            ?: (if (isRecipe) catalogConfig?.recipeDefaultModelId.orEmpty() else "")
        purposeState.value = intent?.getStringExtra("EXTRA_PURPOSE")
            ?: if (isDownload) "Direct model download" else "On-device neural inference"
        modalityState.value = intent?.getStringExtra("EXTRA_RECIPE_MODALITY")
            ?: intent?.getStringExtra("EXTRA_MODALITY")
            ?: "TEXT_LLM"
        packagePayloadState.value = intent?.getStringExtra("EXTRA_PACKAGE_PAYLOAD")
    }

    private fun startDownload(
        model: CatalogModel,
        treeUri: Uri,
    ) {
        val sidecarJson =
            JSONObject()
                .apply {
                    put("id", model.id)
                    put("display_name", model.name)
                    put("modality", model.modalityCode)
                    put("tier", model.tier)
                    put("context_window", if (model.modalityCode == "TEXT_TO_IMAGE") 77 else 2048)
                    put(
                        "engine",
                        when (model.modalityCode) {
                            "TEXT_TO_IMAGE" -> "STABLE_DIFFUSION_CPP"
                            "STT" -> "WHISPER_CPP"
                            "TTS" -> if (model.isPackage) "PHONON_ONNX" else "PIPER"
                            else -> "LLAMA_CPP"
                        },
                    )
                }.toString()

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

        if (model.isPackage) {
            val packageFilesArray =
                JSONArray().apply {
                    for (f in model.packageFiles) {
                        put(
                            JSONObject().apply {
                                put("path", f.path)
                                put("url", f.downloadUrl)
                                if (f.sizeBytes > 0) put("size_bytes", f.sizeBytes)
                            },
                        )
                    }
                }
            inputDataBuilder.putString(ModelDownloadWorker.KEY_PACKAGE_FILES_JSON, packageFilesArray.toString())
            inputDataBuilder.putString(ModelDownloadWorker.KEY_TARGET_DIR_NAME, model.id)
            if (!model.manifestJson.isNullOrBlank()) {
                inputDataBuilder.putString(ModelDownloadWorker.KEY_MANIFEST_JSON, model.manifestJson)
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

        WorkManager.getInstance(this).enqueue(request)
        Toast.makeText(this, "Started download for ${model.name}. Check notification shade for progress.", Toast.LENGTH_LONG).show()
    }
}
