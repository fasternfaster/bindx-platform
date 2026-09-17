package org.bindx.manager.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.downloader.ModelDownloadWorker
import org.bindx.manager.marketplace.HuggingFaceMarketplace
import org.bindx.manager.marketplace.MarketplaceModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

data class CatalogModel(
    val id: String,
    val name: String,
    val taskTag: String,            // "Text Generation", "Automatic Speech Recognition"
    val taskColor: Color,
    val modalityCode: String,       // TEXT_LLM, STT
    val tier: String,               // NANO, SMALL, MEDIUM
    val sizeText: String,
    val compatibilityBadge: String,
    val isFeatured: Boolean,
    val description: String,
    val downloadUrl: String
)

data class InstalledFileInfo(
    val name: String,
    val sizeBytes: Long,
    val documentFile: DocumentFile
)

class MainActivity : ComponentActivity() {

    private val catalog = listOf(
        CatalogModel(
            id = "qwen2.5-0.5b-instruct-q4_k_m",
            name = "Qwen 2.5 0.5B Instruct",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "NANO",
            sizeText = "398 MB",
            compatibilityBadge = "Runs smoothly on any phone",
            isFeatured = true,
            description = "Alibaba's ultra-efficient 0.5B assistant. Exceptional multilingual ability, coding, reasoning, and low memory consumption.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"
        ),
        CatalogModel(
            id = "bk-sdm-tiny-lcm",
            name = "BK-SDM-Tiny LCM (Image Gen)",
            taskTag = "Text-to-Image Generation",
            taskColor = Color(0xFFEC4899),
            modalityCode = "TEXT_TO_IMAGE",
            tier = "SMALL",
            sizeText = "320 MB",
            compatibilityBadge = "Fast 2-4 step mobile diffusion",
            isFeatured = true,
            description = "Pruned 323M parameter Stable Diffusion with LCM distillation. Generates 512x512 images directly on-device in 2-4 steps.",
            downloadUrl = "https://huggingface.co/nota-ai/bk-sdm-tiny-lcm/resolve/main/unet/diffusion_pytorch_model.safetensors"
        ),
        CatalogModel(
            id = "ggml-tiny.en",
            name = "Whisper Tiny STT",
            taskTag = "Automatic Speech Recognition",
            taskColor = Color(0xFF3B82F6),
            modalityCode = "STT",
            tier = "NANO",
            sizeText = "75 MB",
            compatibilityBadge = "Instant on-device transcription",
            isFeatured = true,
            description = "Ultra-fast, private speech-to-text with zero cloud access. Transcribes voice notes near real-time.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"
        ),
        CatalogModel(
            id = "piper-en-us-lessac",
            name = "Piper Voice en_US (TTS)",
            taskTag = "Text-to-Speech",
            taskColor = Color(0xFF10B981),
            modalityCode = "TTS",
            tier = "NANO",
            sizeText = "35 MB",
            compatibilityBadge = "Ultra-fast neural speech synthesis",
            isFeatured = true,
            description = "Natural sounding on-device neural voice. Reads responses out loud with zero internet connection.",
            downloadUrl = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx"
        ),
        CatalogModel(
            id = "smollm2-360m-instruct",
            name = "SmolLM2 360M",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "NANO",
            sizeText = "258 MB",
            compatibilityBadge = "Runs smoothly on any phone",
            isFeatured = false,
            description = "Ultra-compact language model. Instant response, extremely low battery usage. Best for quick grammar fixes and short notes.",
            downloadUrl = "https://huggingface.co/matheusUema/SmolLM2-360M-Instruct-Q4_K_M-GGUF/resolve/main/smollm2-360m-instruct-q4_k_m.gguf"
        ),
        CatalogModel(
            id = "llama-3.2-1b-instruct",
            name = "Llama 3.2 1B",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "SMALL",
            sizeText = "770 MB",
            compatibilityBadge = "Recommended for everyday phones",
            isFeatured = false,
            description = "Meta's lightweight on-device assistant. Great for natural conversations and task planning.",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf"
        ),
        CatalogModel(
            id = "qwen2.5-1.5b-instruct",
            name = "Qwen2.5 1.5B",
            taskTag = "Text Generation",
            taskColor = Color(0xFFF59E0B),
            modalityCode = "TEXT_LLM",
            tier = "SMALL",
            sizeText = "1.04 GB",
            compatibilityBadge = "Recommended for everyday phones",
            isFeatured = false,
            description = "Balanced intelligent model with excellent reasoning, coding, and summarization abilities.",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"
        ),
        CatalogModel(
            id = "whisper-small-stt",
            name = "Whisper Small STT",
            taskTag = "Automatic Speech Recognition",
            taskColor = Color(0xFF3B82F6),
            modalityCode = "STT",
            tier = "SMALL",
            sizeText = "465 MB",
            compatibilityBadge = "Fast transcription on modern chips",
            isFeatured = false,
            description = "Transcribes meetings and voice notes into written text with zero internet access.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin"
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as ModelManagerApp

        val isRecipeMode = intent?.action == "org.bindx.manager.action.FULFILL_RECIPE"
        val recipeCallingApp = intent?.getStringExtra("EXTRA_CALLING_APP_NAME") ?: "Spoke App"
        val recipePurpose = intent?.getStringExtra("EXTRA_PURPOSE") ?: "On-device neural inference"
        val recipeSuggestedModel = intent?.getStringExtra("EXTRA_SUGGESTED_MODEL") ?: "qwen2.5-0.5b-instruct-q4_k_m"
        val recipeModality = intent?.getStringExtra("EXTRA_RECIPE_MODALITY") ?: "TEXT_LLM"

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212)
                ) {
                    ManagerDashboard(
                        app = app,
                        catalog = catalog,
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
                        }
                    )
                }
            }
        }
    }

    private fun startDownload(model: CatalogModel, treeUri: Uri) {
        val sidecarJson = JSONObject().apply {
            put("id", model.id)
            put("display_name", model.name)
            put("modality", model.modalityCode)
            put("tier", model.tier)
            put("context_window", if (model.modalityCode == "TEXT_TO_IMAGE") 77 else 2048)
            put("engine", when (model.modalityCode) {
                "TEXT_TO_IMAGE" -> "STABLE_DIFFUSION_CPP"
                "STT" -> "WHISPER_CPP"
                "TTS" -> "PIPER"
                else -> "LLAMA_CPP"
            })
        }.toString()

        val inputData = workDataOf(
            ModelDownloadWorker.KEY_MODEL_URL to model.downloadUrl,
            ModelDownloadWorker.KEY_MODEL_ID to model.id,
            ModelDownloadWorker.KEY_DISPLAY_NAME to model.name,
            ModelDownloadWorker.KEY_SAF_URI to treeUri.toString(),
            ModelDownloadWorker.KEY_SIDECAR_JSON to sidecarJson
        )

        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(inputData)
            .addTag("model_download")
            .addTag(model.id)
            .build()

        WorkManager.getInstance(this).enqueue(request)
        Toast.makeText(this, "Started download for ${model.name}. Check notification shade for progress.", Toast.LENGTH_LONG).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManagerDashboard(
    app: ModelManagerApp,
    catalog: List<CatalogModel>,
    isRecipeMode: Boolean,
    recipeCallingApp: String,
    recipePurpose: String,
    recipeSuggestedModel: String,
    recipeModality: String,
    onFulfillComplete: () -> Unit,
    onDownload: (CatalogModel, Uri) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val prefs = remember { context.getSharedPreferences("model_manager_prefs", Context.MODE_PRIVATE) }
    var selectedTreeUri by remember {
        mutableStateOf(prefs.getString("selected_tree_uri", null)?.let { Uri.parse(it) })
    }
    var pendingDownload by remember { mutableStateOf<((Uri) -> Unit)?>(null) }
    var selectedTagFilter by remember { mutableStateOf("ALL") }
    var showLegend by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    // Live Marketplace search state (auto-populated by default)
    var liveSearchQuery by remember { mutableStateOf("") }
    var liveMarketplaceResults by remember { mutableStateOf<List<MarketplaceModel>>(emptyList()) }
    var isSearchingLive by remember { mutableStateOf(false) }

    // Installed models in SAF folder
    var installedFiles by remember { mutableStateOf<List<InstalledFileInfo>>(emptyList()) }
    var fileToDelete by remember { mutableStateOf<InstalledFileInfo?>(null) }

    // Auto-fetch popular Hugging Face models on first launch
    LaunchedEffect(Unit) {
        isSearchingLive = true
        liveMarketplaceResults = HuggingFaceMarketplace.searchModels("")
        isSearchingLive = false
    }

    fun refreshInstalledFiles(uri: Uri?) {
        if (uri == null) {
            installedFiles = emptyList()
            return
        }
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val dir = DocumentFile.fromTreeUri(context, uri)
                val files = dir?.listFiles()?.filter {
                    it.name?.endsWith(".gguf", ignoreCase = true) == true ||
                    it.name?.endsWith(".bin", ignoreCase = true) == true ||
                    it.name?.endsWith(".onnx", ignoreCase = true) == true
                }?.map {
                    InstalledFileInfo(it.name ?: "model.gguf", it.length(), it)
                } ?: emptyList()
                installedFiles = files
            } catch (_: Exception) {
                installedFiles = emptyList()
            }
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (_: Exception) {}
            prefs.edit().putString("selected_tree_uri", uri.toString()).apply()
            selectedTreeUri = uri
            refreshInstalledFiles(uri)
            pendingDownload?.invoke(uri)
            pendingDownload = null
        }
    }

    fun requireFolderAndDownload(downloadAction: (Uri) -> Unit) {
        if (selectedTreeUri != null) {
            downloadAction(selectedTreeUri!!)
        } else {
            pendingDownload = downloadAction
            folderLauncher.launch(null)
        }
    }

    LaunchedEffect(selectedTreeUri) {
        if (selectedTreeUri != null) {
            refreshInstalledFiles(selectedTreeUri)
        }
    }

    val workInfos by WorkManager.getInstance(context)
        .getWorkInfosByTagFlow("model_download")
        .collectAsState(initial = emptyList())

    val activeDownloads = remember(workInfos) {
        workInfos.filter {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
        }
    }

    LaunchedEffect(workInfos) {
        val anyFinished = workInfos.any { it.state == WorkInfo.State.SUCCEEDED }
        if (anyFinished) {
            refreshInstalledFiles(selectedTreeUri)
        }
    }

    var geminiKey by remember { mutableStateOf(app.vault.getApiKey("GEMINI") ?: "") }
    var showSavedMessage by remember { mutableStateOf(false) }

    // Focused 1-Tap Recipe Modal Bottom Sheet
    if (isRecipeMode) {
        AlertDialog(
            onDismissRequest = onFulfillComplete,
            title = {
                Text("$recipeCallingApp Setup", fontWeight = FontWeight.Bold, color = Color.White)
            },
            text = {
                Column {
                    Text(
                        "\"$recipeCallingApp\" needs an on-device language model for:",
                        fontSize = 13.sp,
                        color = Color(0xFFDDDDDD)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "â€¢ $recipePurpose",
                        fontSize = 12.sp,
                        color = Color(0xFF00E676),
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        color = Color(0xFF1E1E1E),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Recommended Model:", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                            Text("ðŸ“¦ $recipeSuggestedModel", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 13.sp)
                            Text("âš¡ Optimized for on-device offline processing", fontSize = 11.sp, color = Color(0xFF00B0FF))
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val matched = catalog.find { it.id == recipeSuggestedModel } ?: catalog.first()
                        requireFolderAndDownload { uri ->
                            onDownload(matched, uri)
                            onFulfillComplete()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF))
                ) {
                    Text(if (selectedTreeUri != null) "Download & Continue" else "Select Folder First")
                }
            },
            dismissButton = {
                TextButton(onClick = onFulfillComplete) {
                    Text("Cancel", color = Color.White)
                }
            }
        )
    }

    // Delete Confirmation Dialog
    if (fileToDelete != null) {
        val target = fileToDelete!!
        AlertDialog(
            onDismissRequest = { fileToDelete = null },
            title = { Text("Delete Model File?", fontWeight = FontWeight.Bold, color = Color.White) },
            text = {
                Text(
                    "Are you sure you want to delete '${target.name}' (${target.sizeBytes / (1024 * 1024)} MB)? This will immediately reclaim storage space.",
                    color = Color(0xFFCCCCCC)
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val toDelete = target
                        fileToDelete = null
                        coroutineScope.launch(Dispatchers.IO) {
                            try {
                                val baseName = toDelete.name.substringBeforeLast(".")
                                val parent = toDelete.documentFile.parentFile
                                parent?.findFile("$baseName.json")?.delete()
                            } catch (_: Exception) {}
                            toDelete.documentFile.delete()
                            refreshInstalledFiles(selectedTreeUri)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252))
                ) {
                    Text("Delete", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { fileToDelete = null }) {
                    Text("Cancel", color = Color.White)
                }
            }
        )
    }

    val filteredCatalog = catalog.filter { model ->
        selectedTagFilter == "ALL" || model.taskTag == selectedTagFilter
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("AI Model Manager", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 18.sp)
                        Text(
                            "Discover & Download Models for BindX",
                            fontSize = 11.sp,
                            color = Color(0xFF00E676)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showLegend = !showLegend }) {
                        Icon(Icons.Default.HelpOutline, contentDescription = "Help Guide", tint = Color(0xFF00B0FF))
                    }
                    IconButton(onClick = { showSettings = !showSettings }) {
                        Icon(Icons.Default.Tune, contentDescription = "Settings", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1E1E1E))
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Plain-English Guide & Acronym Legend Card
            if (showLegend) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2A38)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Hugging Face Taxonomy Guide", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("â€¢ Text Generation: Large Language Models for chat, reasoning, writing, and coding.", fontSize = 12.sp, color = Color(0xFFDDDDDD))
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("â€¢ Automatic Speech Recognition: Transcribes speech into text locally.", fontSize = 12.sp, color = Color(0xFFDDDDDD))
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("â€¢ GGUF: The universal format for running quantized neural models efficiently on device CPUs and NPUs.", fontSize = 12.sp, color = Color(0xFFDDDDDD))
                        }
                    }
                }
            }

            // 2. Storage Folder Selection (Clean & Collapsible via settings)
            if (showSettings) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFF333333))
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Folder, contentDescription = null, tint = Color(0xFF7C4DFF), modifier = Modifier.size(28.dp))
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Model Storage Folder", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
                                Text(
                                    if (selectedTreeUri != null) "Active: ${selectedTreeUri?.path?.substringAfterLast(":")}" else "Tap to choose where models will be saved",
                                    fontSize = 12.sp,
                                    color = if (selectedTreeUri != null) Color(0xFF00E676) else Color(0xFFAAAAAA)
                                )
                            }
                            Button(
                                onClick = { folderLauncher.launch(null) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(if (selectedTreeUri != null) "Change" else "Select", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Active Downloads Live Progress Section
            if (activeDownloads.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF162534)),
                        border = BorderStroke(1.dp, Color(0xFF00B0FF)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF00B0FF)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    "Active Downloads (${activeDownloads.size})",
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    fontSize = 14.sp
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            activeDownloads.forEach { workInfo ->
                                val progress = workInfo.progress.getInt(ModelDownloadWorker.KEY_PROGRESS, 0)
                                val modelTag = workInfo.tags.firstOrNull { it != "model_download" && !it.startsWith("com.") && !it.contains(":") } ?: "Model"
                                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(modelTag, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
                                        Text(
                                            if (progress > 0) "$progress%" else "Starting...",
                                            fontSize = 11.sp,
                                            color = Color(0xFF00B0FF),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { if (progress > 0) progress / 100f else 0.05f },
                                        modifier = Modifier.fillMaxWidth().height(6.dp),
                                        color = Color(0xFF00B0FF),
                                        trackColor = Color(0xFF333333)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. First-Time Setup Choices (Slide-Style Fact Cards)
            item {
                Text("Get Started in BindX", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            }

            // Quick Starter Slide Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF132418)),
                    border = BorderStroke(1.dp, Color(0xFF00E676)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF00E676).copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, Color(0xFF00E676).copy(alpha = 0.5f))
                            ) {
                                Text(
                                    "âš¡ QUICK STARTER",
                                    color = Color(0xFF00E676),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            Text("258 MB", color = Color(0xFF00E676), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("SmolLM2 360M Instruct", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f))
                            ) {
                                Text("Text Generation", color = Color(0xFFF59E0B), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("â€¢ Quantization: Q4_K_M GGUF format", fontSize = 12.sp, color = Color(0xFFCCCCCC))
                        Text("â€¢ RAM Footprint: < 400 MB (Runs on any phone)", fontSize = 12.sp, color = Color(0xFFCCCCCC))
                        Text("â€¢ Latency: Instant responses with minimal battery drain", fontSize = 12.sp, color = Color(0xFFCCCCCC))
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = {
                                requireFolderAndDownload { uri ->
                                    onDownload(catalog.first(), uri)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676), contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download SmolLM2 Starter (258 MB)", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Go for Broke Slide Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1F1735)),
                    border = BorderStroke(1.dp, Color(0xFFB388FF)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFFB388FF).copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, Color(0xFFB388FF).copy(alpha = 0.6f))
                            ) {
                                Text(
                                    "ðŸ”¥ GO FOR BROKE SUITE",
                                    color = Color(0xFFD1C4E9),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            Text("Total: ~2.53 GB", color = Color(0xFFB388FF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Complete 4-Model On-Device AI Suite", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                        Spacer(modifier = Modifier.height(10.dp))

                        // Fact 1: SmolLM2 360M
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text("â€¢", color = Color(0xFFB388FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("SmolLM2 360M Instruct", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f))
                                ) {
                                    Text("Text Generation", color = Color(0xFFF59E0B), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                }
                            }
                            Text("258 MB", color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }

                        // Fact 2: Llama 3.2 1B
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text("â€¢", color = Color(0xFFB388FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Llama 3.2 1B Instruct", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f))
                                ) {
                                    Text("Text Generation", color = Color(0xFFF59E0B), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                }
                            }
                            Text("770 MB", color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }

                        // Fact 3: Qwen 2.5 1.5B
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text("â€¢", color = Color(0xFFB388FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Qwen 2.5 1.5B Instruct", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f))
                                ) {
                                    Text("Text Generation", color = Color(0xFFF59E0B), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                }
                            }
                            Text("1.04 GB", color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }

                        // Fact 4: Whisper Small
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text("â€¢", color = Color(0xFFB388FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Whisper Small", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF3B82F6).copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, Color(0xFF3B82F6).copy(alpha = 0.5f))
                                ) {
                                    Text("Speech Recognition", color = Color(0xFF3B82F6), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                }
                            }
                            Text("465 MB", color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = {
                                requireFolderAndDownload { uri ->
                                    catalog.forEach { model -> onDownload(model, uri) }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB388FF), contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download All 4 Models (2.53 GB)", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // 4. Installed Models Management (View & Delete in Storage Folder)
            if (selectedTreeUri != null) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Installed Models (${installedFiles.size})", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                        TextButton(onClick = { refreshInstalledFiles(selectedTreeUri) }) {
                            Text("Refresh", color = Color(0xFF00B0FF), fontSize = 12.sp)
                        }
                    }
                }

                if (installedFiles.isEmpty()) {
                    item {
                        Text(
                            "No .gguf models currently found in this folder. Download a model below to begin.",
                            fontSize = 12.sp,
                            color = Color(0xFF888888)
                        )
                    }
                } else {
                    items(installedFiles) { fileInfo ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF222222)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF00E676))
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(fileInfo.name, fontWeight = FontWeight.SemiBold, color = Color.White, fontSize = 13.sp)
                                    Text("${fileInfo.sizeBytes / (1024 * 1024)} MB â€¢ Ready in BindX", fontSize = 11.sp, color = Color(0xFFAAAAAA))
                                }
                                IconButton(onClick = { fileToDelete = fileInfo }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete Model", tint = Color(0xFFFF5252))
                                }
                            }
                        }
                    }
                }
            }

            // 5. "Down the Rabbit Hole": Live Hugging Face Market Table
            item {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Down the Rabbit Hole: Hugging Face", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Live directory of community GGUF models directly from Hugging Face Hub.",
                        fontSize = 12.sp,
                        color = Color(0xFFAAAAAA)
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    // Search input
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = liveSearchQuery,
                            onValueChange = { liveSearchQuery = it },
                            placeholder = { Text("Search 3M+ models (e.g. qwen, phi-3, deepseek)...", fontSize = 13.sp) },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                isSearchingLive = true
                                coroutineScope.launch {
                                    liveMarketplaceResults = HuggingFaceMarketplace.searchModels(liveSearchQuery)
                                    isSearchingLive = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B), contentColor = Color.Black)
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "Search", tint = Color.Black)
                        }
                    }

                    if (isSearchingLive) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Color(0xFFF59E0B))
                    }
                }
            }

            if (liveMarketplaceResults.isNotEmpty()) {
                items(liveMarketplaceResults) { liveModel ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF222222)),
                        border = BorderStroke(1.dp, Color(0xFF333333)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(liveModel.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp)
                                    Text("by ${liveModel.author}", fontSize = 11.sp, color = Color(0xFF888888))
                                }

                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0xFFF59E0B).copy(alpha = 0.18f),
                                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
                                ) {
                                    Text(
                                        "Text Generation",
                                        color = Color(0xFFF59E0B),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "âš¡ ${liveModel.downloads} downloads â€¢ â¤ï¸ ${liveModel.likes} â€¢ ${liveModel.estimatedSizeText}",
                                    fontSize = 11.sp,
                                    color = Color(0xFF00E676)
                                )

                                Button(
                                    onClick = {
                                        val converted = CatalogModel(
                                            id = liveModel.id.replace("/", "-"),
                                            name = liveModel.name,
                                            taskTag = "Text Generation",
                                            taskColor = Color(0xFFF59E0B),
                                            modalityCode = "TEXT_LLM",
                                            tier = "SMALL",
                                            sizeText = liveModel.estimatedSizeText,
                                            compatibilityBadge = "Live from Hugging Face",
                                            isFeatured = false,
                                            description = liveModel.description,
                                            downloadUrl = liveModel.downloadUrl
                                        )
                                        requireFolderAndDownload { uri -> onDownload(converted, uri) }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B), contentColor = Color.Black),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Download", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            // 6. Curated Local Catalog
            item {
                Column {
                    Text("Curated Models (${filteredCatalog.size})", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = selectedTagFilter == "ALL",
                                onClick = { selectedTagFilter = "ALL" },
                                label = { Text("All") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedTagFilter == "Text Generation",
                                onClick = { selectedTagFilter = "Text Generation" },
                                label = { Text("Text Generation") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedTagFilter == "Automatic Speech Recognition",
                                onClick = { selectedTagFilter = "Automatic Speech Recognition" },
                                label = { Text("Speech Recognition") }
                            )
                        }
                    }
                }
            }

            items(filteredCatalog) { model ->
                ModelCatalogCard(
                    model = model,
                    isFolderSelected = selectedTreeUri != null,
                    onDownload = {
                        requireFolderAndDownload { uri -> onDownload(model, uri) }
                    }
                )
            }

            // 7. Demoted Advanced Cloud Settings
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.VpnKey, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Advanced: Cloud Fallback API Keys", fontWeight = FontWeight.Medium, color = Color.White, fontSize = 13.sp)
                            }
                            IconButton(onClick = { showSettings = !showSettings }) {
                                Icon(
                                    if (showSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = Color.White
                                )
                            }
                        }

                        AnimatedVisibility(visible = showSettings) {
                            Column(modifier = Modifier.padding(top = 10.dp)) {
                                Text(
                                    "Optional: Store personal API keys securely in the hardware Keystore if you want cloud fallback.",
                                    fontSize = 11.sp,
                                    color = Color(0xFFAAAAAA)
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                OutlinedTextField(
                                    value = geminiKey,
                                    onValueChange = { geminiKey = it },
                                    label = { Text("Gemini API Key") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Spacer(modifier = Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            app.vault.storeApiKey("GEMINI", geminiKey)
                                            showSavedMessage = true
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF))
                                    ) {
                                        Text("Save Key")
                                    }
                                    if (app.vault.hasApiKey("GEMINI")) {
                                        OutlinedButton(onClick = {
                                            app.vault.removeApiKey("GEMINI")
                                            geminiKey = ""
                                        }) {
                                            Text("Clear")
                                        }
                                    }
                                }
                                if (showSavedMessage) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text("Key safely stored in Keystore.", color = Color(0xFF00E676), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModelCatalogCard(
    model: CatalogModel,
    isFolderSelected: Boolean,
    onDownload: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF242424)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(model.name, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = model.taskColor.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, model.taskColor.copy(alpha = 0.45f))
                        ) {
                            Text(
                                text = model.taskTag,
                                color = model.taskColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "${model.sizeText} â€¢ Tier: ${model.tier}",
                        fontSize = 11.sp,
                        color = Color(0xFFAAAAAA)
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF16291C)
                    ) {
                        Text(
                            text = "â— ${model.compatibilityBadge}",
                            color = Color(0xFF00E676),
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Button(
                    onClick = onDownload,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isFolderSelected) "Download" else "Set Folder", fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                model.description,
                fontSize = 12.sp,
                color = Color(0xFFCCCCCC),
                lineHeight = 16.sp
            )
        }
    }
}
