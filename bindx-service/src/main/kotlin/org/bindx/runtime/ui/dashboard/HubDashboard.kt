package org.bindx.runtime.ui.dashboard

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.privacy.AuditRetention
import org.bindx.runtime.privacy.ConsentPrefs
import org.bindx.runtime.storage.SafModelLoader
import org.bindx.runtime.ui.apps.AppPermissionsDialog
import org.bindx.runtime.ui.dashboard.tabs.AppsTabContent
import org.bindx.runtime.ui.dashboard.tabs.HubTab
import org.bindx.runtime.ui.dashboard.tabs.InspectorTabContent
import org.bindx.runtime.ui.dashboard.tabs.ModelsTabContent
import org.bindx.runtime.ui.dashboard.tabs.SettingsTabContent
import org.bindx.runtime.ui.inspector.InspectorFullscreenImageHostState
import org.bindx.runtime.ui.inspector.InspectorFullscreenImageViewer
import org.bindx.runtime.ui.inspector.LocalInspectorFullscreenImageHost
import org.bindx.runtime.ui.inspector.copyInspectorBitmapToClipboard
import org.bindx.runtime.ui.inspector.saveInspectorBitmapToGallery
import org.bindx.runtime.ui.models.ModelTuningSheet
import org.bindx.runtime.ui.models.RenameModelDialog
import org.bindx.runtime.ui.models.StarterModelsDialog
import org.bindx.runtime.ui.statuschrome.HubModelChromeBus
import org.bindx.runtime.ui.statuschrome.ModelStatusParkingStrip
import org.bindx.runtime.ui.statuschrome.snapshotResidentSlots
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HubDashboard(
    app: BindXApplication,
    isManagerInstalled: Boolean,
    requestedModality: String? = null,
    onClearRequestedModality: () -> Unit = {},
    onOpenManager: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val apps by app.database.authorizedAppDao().getAllAppsFlow().collectAsState(initial = emptyList())
    val models by app.database.localModelDao().getAllModelsFlow().collectAsState(initial = emptyList())
    val chromeSlots by HubModelChromeBus.slots.collectAsState(initial = emptyList())
    val chromeModelName by HubModelChromeBus.primaryModelName.collectAsState(initial = null)

    // Best-effort poll: refresh parking strip from engine residency (IPC-01.2 AIDL still Future).
    LaunchedEffect(app) {
        while (true) {
            val (snap, primary) = snapshotResidentSlots(app)
            HubModelChromeBus.publishResidents(snap, primary)
            delay(750)
        }
    }
    val auditLogs by app.database.inferenceAuditDao().getRecentLogsFlow().collectAsState(initial = emptyList())

    val prefs = remember { app.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE) }
    var auditRetentionDays by remember {
        mutableIntStateOf(AuditRetention.retentionDays(app))
    }
    var keepUserVoice by remember {
        mutableStateOf(AuditRetention.keepUserVoice(app))
    }
    var defaultConsentDurationHours by remember {
        mutableIntStateOf(ConsentPrefs.defaultDurationHours(app))
    }
    var configuredFolderUris by remember {
        mutableStateOf(app.safModelLoader.getConfiguredFolderUris())
    }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "configured_folder_uris" || key == "selected_folder_uri") {
                configuredFolderUris = app.safModelLoader.getConfiguredFolderUris()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    fun rescanModels(uris: Set<String>? = null) {
        coroutineScope.launch(Dispatchers.IO) {
            val targetUris = uris ?: app.safModelLoader.getConfiguredFolderUris()
            Log.i("HubDashboard", "rescanModels invoked. targetUris: $targetUris")
            withContext(Dispatchers.Main) {
                configuredFolderUris = targetUris
            }
            val detected = app.safModelLoader.scanAllAvailableModels(targetUris.map { Uri.parse(it) })
            Log.i("HubDashboard", "scanAllAvailableModels returned ${detected.size} models: ${detected.map { it.displayName }}")
            val updated = app.commitIndexedModels(detected)
            Log.i("HubDashboard", "RESCAN_COMPLETE: ${updated.size} models indexed across ${targetUris.size} folders: ${updated.map { it.displayName }}")
        }
    }

    var textEnabled by remember { mutableStateOf(app.lifecycleManager.isTextEnabled) }
    var audioEnabled by remember { mutableStateOf(app.lifecycleManager.isAudioEnabled) }
    var visionEnabled by remember { mutableStateOf(app.lifecycleManager.isVisionEnabled) }
    var showSettings by remember { mutableStateOf(false) }
    var modelToDelete by remember { mutableStateOf<LocalModelEntity?>(null) }
    var modelToTune by remember { mutableStateOf<LocalModelEntity?>(null) }
    var modelToRename by remember { mutableStateOf<LocalModelEntity?>(null) }
    var selectedAppForPermissions by remember { mutableStateOf<AuthorizedApp?>(null) }
    var showStarterGuideDialog by remember { mutableStateOf(false) }

    val allDisplayApps = apps

    val tabs = remember { HubTab.entries.toTypedArray() }
    val pagerState = rememberPagerState(pageCount = { tabs.size })

    // One-shot: collapse file:// + content:// aliases in prefs on Hub start.
    LaunchedEffect(Unit) {
        val migrated = app.safModelLoader.getConfiguredFolderUris()
        configuredFolderUris = migrated
        rescanModels(migrated)
    }

    // Re-migrate when Models tab appears so UI never stays on stale twins.
    LaunchedEffect(pagerState.currentPage) {
        if (tabs[pagerState.currentPage] == HubTab.MODELS) {
            val migrated = app.safModelLoader.getConfiguredFolderUris()
            if (migrated != configuredFolderUris) {
                configuredFolderUris = migrated
            }
        }
    }

    LaunchedEffect(requestedModality) {
        if (requestedModality != null) {
            pagerState.animateScrollToPage(HubTab.MODELS.ordinal)
        }
    }

    if (modelToTune != null) {
        ModelTuningSheet(
            app = app,
            model = modelToTune!!,
            onDismiss = { modelToTune = null },
            onRename = { target ->
                modelToRename = target
            },
            onDelete = { target ->
                modelToDelete = target
            },
            onToggleEnabled = { target, isEnabled ->
                if (modelToTune?.modelId == target.modelId) {
                    modelToTune = target.copy(isAvailable = isEnabled)
                }
                coroutineScope.launch(Dispatchers.IO) {
                    app.database.localModelDao().updateAvailability(target.modelId, isEnabled)
                    app.getSharedPreferences(SafModelLoader.PREFS_DISABLED_MODELS, Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean(target.modelId, !isEnabled)
                        .apply()
                }
            },
        )
    }

    if (selectedAppForPermissions != null) {
        AppPermissionsDialog(
            app = selectedAppForPermissions!!,
            onDismiss = { selectedAppForPermissions = null },
            onSave = { updated ->
                coroutineScope.launch(Dispatchers.IO) {
                    app.database.authorizedAppDao().insertOrUpdate(updated)
                }
            },
            onRevoke = { revoked ->
                coroutineScope.launch(Dispatchers.IO) {
                    app.database.authorizedAppDao().revokeApp(revoked.packageName)
                }
                selectedAppForPermissions = null
            },
        )
    }

    if (modelToDelete != null) {
        val target = modelToDelete!!
        AlertDialog(
            onDismissRequest = { modelToDelete = null },
            title = { Text("Delete Model?", fontWeight = FontWeight.Bold, color = Color.White) },
            text = {
                Text(
                    "Are you sure you want to delete '${target.displayName}' (${target.sizeBytes / (1024 * 1024)} MB)? This will permanently free up device storage.",
                    color = Color(0xFFCCCCCC),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val toRemove = target
                        modelToDelete = null
                        coroutineScope.launch(Dispatchers.IO) {
                            try {
                                val uri = Uri.parse(toRemove.fileUriString)
                                if (uri.scheme == "file") {
                                    File(uri.path ?: "").delete()
                                    val jsonPath = uri.path?.substringBeforeLast(".") + ".json"
                                    File(jsonPath).delete()
                                } else {
                                    DocumentsContract.deleteDocument(app.contentResolver, uri)
                                }
                            } catch (_: Exception) {}
                            app.database.localModelDao().deleteModel(toRemove.modelId)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252)),
                ) {
                    Text("Delete", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { modelToDelete = null }) {
                    Text("Cancel", color = Color.White)
                }
            },
        )
    }

    if (modelToRename != null) {
        RenameModelDialog(
            app = app,
            model = modelToRename!!,
            coroutineScope = coroutineScope,
            onDismiss = { modelToRename = null },
        )
    }

    if (showStarterGuideDialog) {
        StarterModelsDialog(
            app = app,
            models = models,
            isManagerInstalled = isManagerInstalled,
            coroutineScope = coroutineScope,
            onDismiss = { showStarterGuideDialog = false },
            onOpenManager = onOpenManager,
            onRescan = { rescanModels() },
        )
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            app.safModelLoader.persistUriPermission(uri)
            val current = app.safModelLoader.getConfiguredFolderUris()
            val updated = app.safModelLoader.dedupeFolderUris(current + uri.toString())
            configuredFolderUris = updated
            prefs.edit()
                .putString("selected_folder_uri", uri.toString())
                .putStringSet("configured_folder_uris", updated.toHashSet())
                .apply()
            rescanModels(updated)
        }
    }

    val onRemoveFolder: (String) -> Unit = { folderUriStr ->
        val current = app.safModelLoader.getConfiguredFolderUris()
        // Drop every alias that shares the same display/canonical path.
        val updated = app.safModelLoader.removeFolderAliases(current, folderUriStr)
        configuredFolderUris = updated
        val singleFolder = prefs.getString("selected_folder_uri", null)
        val edit = prefs.edit().putStringSet("configured_folder_uris", updated.toHashSet())
        if (singleFolder != null && singleFolder !in updated) {
            edit.putString("selected_folder_uri", updated.firstOrNull())
        }
        edit.apply()
        rescanModels(updated)
    }

    val context = LocalContext.current
    val inspectorFullscreenHost = remember { InspectorFullscreenImageHostState() }

    CompositionLocalProvider(LocalInspectorFullscreenImageHost provides inspectorFullscreenHost) {
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    Column {
                        TopAppBar(
                            title = {
                                Column {
                                    Text("BindX", fontWeight = FontWeight.Bold, color = Color.White)
                                    Text(
                                        "On-Device Intelligence, Under Your Control",
                                        fontSize = 12.sp,
                                        color = Color(0xFF00E676),
                                    )
                                }
                            },
                            actions = {
                                // Product chrome: parking strip OUTSIDE model chip (ENG-02.8).
                                if (chromeSlots.isNotEmpty()) {
                                    ModelStatusParkingStrip(
                                        slots = chromeSlots,
                                        modifier = Modifier.padding(end = 6.dp),
                                        // Future: legend / animated explainer on tap.
                                        onSlotClick = null,
                                    )
                                }
                                // Compact model-name chip (not stretched to host morph chrome).
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = Color(0xFF2A2A2A),
                                    modifier =
                                        Modifier
                                            .padding(end = 10.dp)
                                            .height(36.dp)
                                            .widthIn(max = 140.dp)
                                            .clickable {
                                                coroutineScope.launch {
                                                    pagerState.animateScrollToPage(HubTab.MODELS.ordinal)
                                                }
                                            },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = chromeModelName?.substringBefore(" (")?.take(18)
                                                ?: if (models.isEmpty()) "No models" else "Models",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1E1E1E)),
                        )
                        TabRow(
                            selectedTabIndex = pagerState.currentPage,
                            containerColor = Color(0xFF1E1E1E),
                            contentColor = Color(0xFF00E676),
                            indicator = { tabPositions ->
                                TabRowDefaults.SecondaryIndicator(
                                    modifier = Modifier.tabIndicatorOffset(tabPositions[pagerState.currentPage]),
                                    color = Color(0xFF00E676),
                                )
                            },
                            divider = {
                                HorizontalDivider(color = Color(0xFF2C2C2C))
                            },
                        ) {
                            tabs.forEachIndexed { index, tab ->
                                val selected = pagerState.currentPage == index
                                val badgeCount = when (tab) {
                                    HubTab.MODELS -> models.size
                                    HubTab.APPS -> allDisplayApps.size
                                    else -> null
                                }

                                Tab(
                                    selected = selected,
                                    onClick = {
                                        coroutineScope.launch {
                                            pagerState.animateScrollToPage(index)
                                        }
                                    },
                                    // Badge overlays the icon so title rows stay the same height —
                                    // inline count chips next to labels were shifting icon/text alignment.
                                    icon = {
                                        BadgedBox(
                                            badge = {
                                                if (badgeCount != null && badgeCount > 0) {
                                                    Badge(
                                                        modifier = Modifier.offset(x = 6.dp, y = (-8).dp),
                                                        containerColor = if (selected) Color(0xFF00E676) else Color(0xFF546E7A),
                                                        contentColor = if (selected) Color(0xFF003300) else Color.White,
                                                    ) {
                                                        Text(
                                                            text = badgeCount.toString(),
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                        )
                                                    }
                                                }
                                            },
                                        ) {
                                            Icon(
                                                imageVector = tab.icon,
                                                contentDescription = tab.title,
                                                tint = if (selected) Color(0xFF00E676) else Color(0xFF9E9E9E),
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    },
                                    text = {
                                        Text(
                                            text = tab.title,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) Color(0xFF00E676) else Color(0xFF9E9E9E),
                                        )
                                    },
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) { page ->
                    when (tabs[page]) {
                        HubTab.MODELS -> ModelsTabContent(
                            models = models,
                            isManagerInstalled = isManagerInstalled,
                            requestedModality = requestedModality,
                            onClearRequestedModality = onClearRequestedModality,
                            onOpenManager = onOpenManager,
                            onOpenStarterGuide = { showStarterGuideDialog = true },
                            onRenameModel = { modelToRename = it },
                            onTuneModel = { modelToTune = it },
                            onDeleteModel = { modelToDelete = it },
                            configuredFolderUris = configuredFolderUris,
                            onAddFolder = { folderPickerLauncher.launch(null) },
                            onRescan = { rescanModels() },
                            onRemoveFolder = onRemoveFolder,
                        )

                        HubTab.APPS -> AppsTabContent(
                            apps = allDisplayApps,
                            onManageApp = { selectedAppForPermissions = it },
                            onRevokeApp = { target ->
                                coroutineScope.launch(Dispatchers.IO) {
                                    app.database.authorizedAppDao().revokeApp(target.packageName)
                                }
                            },
                        )

                        HubTab.INSPECTOR -> InspectorTabContent(
                            auditLogs = auditLogs,
                        )

                        HubTab.SETTINGS -> SettingsTabContent(
                            textEnabled = textEnabled,
                            audioEnabled = audioEnabled,
                            visionEnabled = visionEnabled,
                            isSwitchesExpanded = showSettings,
                            onToggleSwitchesExpand = { showSettings = !showSettings },
                            onTextEnabledChange = {
                                textEnabled = it
                                app.lifecycleManager.isTextEnabled = it
                            },
                            onAudioEnabledChange = {
                                audioEnabled = it
                                app.lifecycleManager.isAudioEnabled = it
                            },
                            onVisionEnabledChange = {
                                visionEnabled = it
                                app.lifecycleManager.isVisionEnabled = it
                            },
                            modelCount = models.size,
                            configuredFolderCount = configuredFolderUris.size,
                            appCount = allDisplayApps.size,
                            auditRetentionDays = auditRetentionDays,
                            keepUserVoice = keepUserVoice,
                            onAuditRetentionDaysChange = {
                                auditRetentionDays = it
                                AuditRetention.setRetentionDays(app, it)
                            },
                            onKeepUserVoiceChange = {
                                keepUserVoice = it
                                AuditRetention.setKeepUserVoice(app, it)
                            },
                            defaultConsentDurationHours = defaultConsentDurationHours,
                            onDefaultConsentDurationHoursChange = {
                                defaultConsentDurationHours = it
                                ConsentPrefs.setDefaultDurationHours(app, it)
                            },
                        )
                    }
                }
            }

            val inspectorFullscreenRequest = inspectorFullscreenHost.request
            if (inspectorFullscreenRequest != null) {
                InspectorFullscreenImageViewer(
                    bitmap = inspectorFullscreenRequest.bitmap,
                    alt = inspectorFullscreenRequest.alt,
                    specs = inspectorFullscreenRequest.specs,
                    onDismiss = { inspectorFullscreenHost.dismiss() },
                    onSave = {
                        saveInspectorBitmapToGallery(
                            context,
                            inspectorFullscreenRequest.bitmap,
                            inspectorFullscreenRequest.alt,
                        )
                    },
                    onCopy = {
                        copyInspectorBitmapToClipboard(context, inspectorFullscreenRequest.bitmap)
                    },
                )
            }
        } // Box
    } // CompositionLocalProvider
}
