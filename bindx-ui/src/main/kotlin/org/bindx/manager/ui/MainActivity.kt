package org.bindx.manager.ui

import android.app.Activity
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.downloader.ModelDownloadWorker
import org.bindx.manager.ui.data.ModelCatalog
import org.bindx.manager.ui.model.CatalogModel
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity() {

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

        val isRecipeMode = intent?.action == "org.bindx.manager.action.FULFILL_RECIPE"
        val recipeCallingApp = intent?.getStringExtra("EXTRA_CALLING_APP_NAME") ?: "Spoke App"
        val recipePurpose = intent?.getStringExtra("EXTRA_PURPOSE") ?: "On-device neural inference"
        val recipeSuggestedModel = intent?.getStringExtra("EXTRA_SUGGESTED_MODEL") ?: catalogConfig?.recipeDefaultModelId.orEmpty()
        val recipeModality = intent?.getStringExtra("EXTRA_RECIPE_MODALITY") ?: "TEXT_LLM"

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212),
                ) {
                    ManagerDashboard(
                        app = app,
                        catalog = catalogConfig?.models.orEmpty(),
                        catalogConfig = catalogConfig,
                        catalogError = catalogError,
                        isRecipeMode = isRecipeMode,
                        recipeCallingApp = recipeCallingApp,
                        recipePurpose = recipePurpose,
                        recipeSuggestedModel = recipeSuggestedModel,
                        recipeModality = recipeModality,
                        onFulfillComplete = {
                            setResult(Activity.RESULT_OK)
                            finish()
                        },
                        onDownload = { model, treeUri ->
                            startDownload(model, treeUri)
                        },
                    )
                }
            }
        }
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

        val inputDataBuilder =
            androidx.work.Data.Builder()
                .putString(ModelDownloadWorker.KEY_MODEL_ID, model.id)
                .putString(ModelDownloadWorker.KEY_DISPLAY_NAME, model.name)
                .putString(ModelDownloadWorker.KEY_SAF_URI, treeUri.toString())
                .putString(ModelDownloadWorker.KEY_SIDECAR_JSON, sidecarJson)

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
