package org.bindx.chat.ui

import android.Manifest
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.chat.audio.SpeechTextSanitizer
import org.bindx.chat.data.InlineQuoteCodec
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.SpeechInCatalog
import org.bindx.chat.tools.ApiScopeToggle
import org.bindx.chat.tools.AskUser
import org.bindx.chat.tools.ComposerDuringAsk
import org.bindx.chat.tools.PictureTools
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.ui.components.*
import org.bindx.chat.ui.components.mermaid.FullscreenMermaidHostState
import org.bindx.chat.ui.components.mermaid.FullscreenMermaidViewer
import org.bindx.chat.ui.components.mermaid.LocalFullscreenMermaidHost
import org.bindx.chat.ui.statuschrome.rememberSpokeParkingSlots
import org.bindx.chat.viewmodel.ChatViewModel
import org.bindx.client.BindXClient
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.DismissKeyboardOnChange
import org.bindx.runtime.common.ui.PlaybackSpeedScaleLabels
import org.bindx.runtime.common.ui.TtsOptionsDialog
import org.bindx.runtime.common.ui.TtsRuleOptions
import org.bindx.runtime.common.ui.html.FullscreenHtmlPreviewHostState
import org.bindx.runtime.common.ui.html.FullscreenHtmlPreviewViewer
import org.bindx.runtime.common.ui.html.LocalFullscreenHtmlPreviewHost
import org.bindx.runtime.common.ui.markdown.FullscreenCodeHostState
import org.bindx.runtime.common.ui.markdown.FullscreenCodeViewer
import org.bindx.runtime.common.ui.markdown.LocalCompactCodeBlocks
import org.bindx.runtime.common.ui.markdown.LocalFullscreenCodeHost
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager
import org.bindx.chat.data.ConversationSearchHit
import org.bindx.chat.data.ConversationSearchOptions
import org.bindx.chat.data.DisplayMessage
import org.bindx.chat.ui.components.ConversationTreeSheet
import org.bindx.chat.ui.components.computeNodeTopScrollOffset
import org.bindx.chat.ui.components.ImageSlashHelpDialog
import org.bindx.chat.ui.components.ImageTuningSheet
import org.bindx.chat.ui.components.PinnedBranchEntry
import org.bindx.chat.ui.statuschrome.ModalityExplainerDialog
import org.bindx.chat.ui.statuschrome.ResidentModalitySlot
import org.bindx.chat.ui.theme.AtmosphericBackground
import org.bindx.chat.ui.theme.ChatTheme
import org.bindx.chat.ui.theme.ChatThemes
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

internal fun visibleMessagesForEdit(
    messages: List<DisplayMessage>,
    editingNodeId: String?,
): List<DisplayMessage> {
    if (editingNodeId == null) return messages
    val idx = messages.indexOfFirst { it.node.id == editingNodeId }
    return if (idx >= 0) messages.subList(0, idx) else messages
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onAttachImageClick: () -> Unit,
    onAttachVideoClick: () -> Unit,
    onTakePhotoClick: () -> Unit,
    onAttachFileClick: () -> Unit,
    onChooseWorkspace: () -> Unit = {},
    onMicClick: () -> Unit,
    onOpenBindXApp: () -> Unit,
    onInstallHubApp: () -> Unit,
    onOpenModelManager: () -> Unit = {},
    activeTheme: ChatTheme = ChatThemes.Abyss,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    var showToolboxBadges by remember { mutableStateOf(false) }
    var showToolboxWebExplainer by remember { mutableStateOf(false) }

    // Never open drawer automatically on orientation change (e.g. rotating phone to landscape)
    LaunchedEffect(configuration.orientation) {
        if (drawerState.isOpen) {
            drawerState.snapTo(DrawerValue.Closed)
        }
        showToolboxBadges = false
    }

    var showModelSheet by remember { mutableStateOf(false) }
    var pickingSlot by remember { mutableStateOf<PipelineSlot?>(null) }
    var ttsOptionsModel by remember { mutableStateOf<ModelOption?>(null) }
    var textOptionsModel by remember { mutableStateOf<ModelOption?>(null) }
    var drawerSearchQuery by remember { mutableStateOf("") }
    var drawerSearchOptions by remember { mutableStateOf(ConversationSearchOptions()) }
    var explainerSlot by remember { mutableStateOf<ResidentModalitySlot?>(null) }
    var showImageTuningSheet by remember { mutableStateOf(false) }
    var speedModalTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    BackHandler(enabled = viewModel.editingPromptNodeId != null) {
        viewModel.cancelEditPrompt()
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    LaunchedEffect(viewModel.preferredTtsVoice) {
        viewModel.refreshSavedTtsSpeed()
    }

    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    LaunchedEffect(showModelSheet, viewModel.showSettingsSheet) {
        if (showModelSheet) {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
        if (showModelSheet || viewModel.showSettingsSheet) {
            showToolboxBadges = false
        }
    }

    LaunchedEffect(showModelSheet) {
        viewModel.setModalityPipelineOpen(showModelSheet)
    }

    LaunchedEffect(viewModel.selectedTextModelId) {
        viewModel.refreshToolsSupported()
    }

    val currentClipboard = LocalClipboardManager.current
    val conversationalClipboard = remember(currentClipboard) {
        ConversationalClipboardManager(currentClipboard)
    }
    val interceptingClipboard = remember(conversationalClipboard) {
        InterceptingClipboardManager(conversationalClipboard)
    }
    val selectionToolbar = remember(interceptingClipboard, viewModel) {
        SpokeSelectionTextToolbar(
            interceptingClipboard = interceptingClipboard,
            onQuote = { info ->
                if (info.text.isNotBlank()) {
                    viewModel.insertQuoteAtCursor(info.text, info.nodeId)
                }
            },
            onSpeak = { info ->
                val spoken = SpeechTextSanitizer.sanitizeForSpeech(info.text)
                if (spoken.isNotBlank()) {
                    viewModel.speakSelectedPassage(info.nodeId, spoken)
                }
            },
        )
    }

    val fullscreenHost = remember { FullscreenImageHostState() }
    val fullscreenMermaidHost = remember { FullscreenMermaidHostState() }
    val fullscreenHtmlHost = remember { FullscreenHtmlPreviewHostState() }
    val fullscreenCodeHost = remember { FullscreenCodeHostState() }

    DismissKeyboardOnChange(
        showModelSheet,
        pickingSlot,
        viewModel.showSettingsSheet,
        drawerState.targetValue,
        viewModel.treeViewerTree != null,
        showImageTuningSheet,
        explainerSlot != null,
        ttsOptionsModel != null,
        textOptionsModel != null,
        speedModalTarget != null,
        viewModel.showVoiceOverlay,
        viewModel.showContextCapacityDialog,
        fullscreenHost.request != null,
        fullscreenMermaidHost.source != null,
        fullscreenHtmlHost.source != null,
        fullscreenCodeHost.request != null,
        viewModel.conversationTree.sessionId,
    )

    LaunchedEffect(viewModel.growNoticeMessage) {
        val notice = viewModel.growNoticeMessage ?: return@LaunchedEffect
        android.widget.Toast.makeText(context, notice, android.widget.Toast.LENGTH_LONG).show()
        viewModel.consumeGrowNotice()
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        viewModel.resolveLocationPermission(granted)
    }

    LaunchedEffect(viewModel.pendingLocationPermissionNonce) {
        if (viewModel.pendingLocationPermissionNonce > 0L) {
            runCatching {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                        Manifest.permission.ACCESS_FINE_LOCATION,
                    ),
                )
            }.onFailure { viewModel.resolveLocationPermission(false) }
        }
    }

    LaunchedEffect(viewModel.pendingWorkspacePickNonce) {
        if (viewModel.pendingWorkspacePickNonce > 0L) {
            runCatching { onChooseWorkspace() }.onFailure { viewModel.resolveWorkspacePick(null) }
        }
    }

    val activeHtmlPreviewCoordinator = remember { org.bindx.runtime.common.ui.html.ActiveHtmlPreviewCoordinator() }
    LaunchedEffect(viewModel.displayMessages.size, viewModel.isGenerating) {
        if (!viewModel.isGenerating) {
            viewModel.refreshCanvasRevisions()
        }
    }

    val codeBlocksDark = when (viewModel.codeBlockThemeMode) {
        org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.DARK -> true
        org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.LIGHT -> false
        org.bindx.runtime.common.ui.markdown.CodeBlockThemeMode.BACKGROUND -> activeTheme.isDark
    }

    CompositionLocalProvider(
        LocalFullscreenImageHost provides fullscreenHost,
        LocalFullscreenMermaidHost provides fullscreenMermaidHost,
        LocalFullscreenHtmlPreviewHost provides fullscreenHtmlHost,
        LocalFullscreenCodeHost provides fullscreenCodeHost,
        LocalCompactCodeBlocks provides viewModel.compactCodeBlocks,
        org.bindx.runtime.common.ui.markdown.LocalCodeBlockDarkTheme provides codeBlocksDark,
        org.bindx.runtime.common.ui.html.LocalActiveHtmlPreviewCoordinator provides activeHtmlPreviewCoordinator,
        org.bindx.runtime.common.ui.html.LocalDefaultAllowExternalWebPreview provides viewModel.allowWebInCodePreview,
        org.bindx.runtime.common.ui.html.LocalTrustedPreviewHosts provides viewModel.trustedPreviewHosts,
        org.bindx.runtime.common.ui.html.LocalTrustPreviewHostsAction provides { viewModel.trustPreviewHosts(it) },
        LocalCanvasRevisions provides viewModel.canvasRevisions,
        LocalOpenInCanvasNodeAction provides { html, msgId -> viewModel.openCodeBlockInCanvas(html, msgId) },
    ) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = !viewModel.showVoiceOverlay &&
                fullscreenHost.request == null &&
                fullscreenMermaidHost.source == null &&
                fullscreenHtmlHost.source == null &&
                fullscreenCodeHost.request == null &&
                viewModel.treeViewerTree == null &&
                !viewModel.showSettingsSheet,
            drawerContent = {
                var searchHits by remember { mutableStateOf<List<ConversationSearchHit>>(emptyList()) }
                var isSearching by remember { mutableStateOf(false) }
                var pinned by remember { mutableStateOf<List<PinnedBranchEntry>>(emptyList()) }
                LaunchedEffect(drawerSearchQuery, drawerSearchOptions, viewModel.sessionsList.size, viewModel.treeViewerRefreshTick) {
                    if (drawerSearchQuery.isBlank()) {
                        searchHits = emptyList()
                        isSearching = false
                        return@LaunchedEffect
                    }
                    isSearching = true
                    kotlinx.coroutines.delay(150L)
                    searchHits = viewModel.searchConversationsAsync(drawerSearchQuery, drawerSearchOptions)
                    isSearching = false
                }
                LaunchedEffect(drawerState.isOpen, viewModel.sessionsList.size, viewModel.treeViewerRefreshTick) {
                    if (drawerState.isOpen) {
                        pinned = viewModel.loadPinnedBranchesAsync()
                    }
                }
                ChatDrawerContent(
                    sessions = viewModel.sessionsList,
                    currentSessionId = viewModel.conversationTree.sessionId,
                    activeTheme = activeTheme,
                    pinnedBranches = pinned,
                    searchQuery = drawerSearchQuery,
                    onSearchQueryChange = { drawerSearchQuery = it },
                    searchOptions = drawerSearchOptions,
                    onSearchOptionsChange = { drawerSearchOptions = it },
                    isSearching = isSearching,
                    searchHits = searchHits,
                    onSelectSearchHit = { hit ->
                        keyboardController?.hide()
                        focusManager.clearFocus()
                        scope.launch { drawerState.close() }
                        viewModel.openSearchHit(hit)
                    },
                    onSelectPinnedBranch = { sessionId, nodeId ->
                        scope.launch { drawerState.close() }
                        viewModel.openSearchHit(sessionId, nodeId)
                    },
                    onUnpinBranch = { sessionId, nodeId ->
                        viewModel.unpinBranch(sessionId, nodeId)
                    },
                    onViewSessionTree = { sessionId ->
                        scope.launch { drawerState.close() }
                        viewModel.openTreeViewer(sessionId)
                    },
                    onNewChatClick = {
                        scope.launch { drawerState.close() }
                        viewModel.startNewChat()
                    },
                    onSelectSession = { sessionId ->
                        scope.launch { drawerState.close() }
                        viewModel.loadSession(sessionId)
                    },
                    onRenameSession = { sessionId, newTitle ->
                        viewModel.renameSession(sessionId, newTitle)
                    },
                    onDeleteSession = { sessionId ->
                        viewModel.deleteSession(sessionId)
                    },
                    onDeleteSessions = { sessionIds ->
                        viewModel.deleteSessions(sessionIds)
                    },
                    onCopySessionText = { sessionId ->
                        viewModel.copySessionText(sessionId, context)
                    },
                    onOpenBindX = onOpenBindXApp,
                    onOpenSettings = {
                        viewModel.openSettings()
                        scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                    },
                    onClose = {
                        scope.launch { drawerState.close() }
                    },
                    isDrawerOpen = drawerState.isOpen,
                )
            },
        ) {
            val spoke = LocalSpokeColors.current
            val showThemeSwitcher by remember(viewModel) {
                derivedStateOf {
                    visibleMessagesForEdit(
                        messages = viewModel.displayMessages,
                        editingNodeId = viewModel.editingPromptNodeId,
                    ).isEmpty() && viewModel.editingPromptNodeId == null
                }
            }
            Box(
                modifier = Modifier.fillMaxSize(),
            ) {
                AtmosphericBackground(
                    theme = activeTheme,
                    modifier = Modifier.matchParentSize(),
                )
                val isPreparingTurn by remember(viewModel) {
                    derivedStateOf {
                        val activeNode = viewModel.displayMessages.lastOrNull { it.node.isGenerating }?.node
                        isTurnPreparing(viewModel.isGenerating, activeNode)
                    }
                }
                val activeGeneratingRoute by remember(viewModel) {
                    derivedStateOf {
                        viewModel.displayMessages.lastOrNull { it.node.isGenerating }?.node?.route
                    }
                }
                val activeBackdrop = chatBackdrop(
                    isPreparing = isPreparingTurn,
                    animationsEnabled = viewModel.backgroundAnimations,
                )
                val selectedTextModel = viewModel.selectedTextModel
                val useLightweightAurora = isGpuAcceleratedBackdrop(
                    route = activeGeneratingRoute,
                    modelFormat = selectedTextModel?.format,
                    isCloud = selectedTextModel?.isCloud == true,
                )
                ChatBackdropLayer(
                    backdrop = activeBackdrop,
                    useLightweightAurora = useLightweightAurora,
                    theme = activeTheme,
                    modifier = Modifier.matchParentSize(),
                )
                val parkingSlots = rememberSpokeParkingSlots(
                    hubConnected = viewModel.hubClient != null,
                    resident = viewModel.effectiveResidentModalities,
                    hubPhases = viewModel.hubParkingPhases,
                    coupled = viewModel.coupledModalities,
                    webApi = viewModel.effectiveWebApiModalities,
                )
                CompositionLocalProvider(
                    LocalBackdropActive provides (activeBackdrop != ChatBackdrop.Black && activeTheme.isDark),
                ) {
                Scaffold(
                    modifier = modifier,
                    topBar = {
                        ChatTopAppBar(
                            currentModelName = viewModel.currentModelName,
                            isHubInstalled = viewModel.isHubInstalled,
                            availableModelsCount = viewModel.availableModels.size,
                            isHubConnected = viewModel.hubClient != null,
                            usedTokens = viewModel.liveContextTokens,
                            maxContextTokens = viewModel.effectiveContextWindow,
                            isLoadingModels = viewModel.isLoadingModels,
                            parkingSlots = parkingSlots,
                            onMenuClick = {
                                showToolboxBadges = false
                                scope.launch { drawerState.open() }
                            },
                            onToolboxClick = {
                                keyboardController?.hide()
                                focusManager.clearFocus()
                                showToolboxBadges = true
                            },
                            toolboxOpen = showToolboxBadges,
                            toolSettings = viewModel.toolSettings,
                            onToolSettingsChange = { viewModel.updateToolSettings(it) },
                            onToolboxDismiss = { showToolboxBadges = false },
                            onRequestWebAccessExplainer = {
                                showToolboxBadges = false
                                showToolboxWebExplainer = true
                            },
                            onWorkspaceFolderWarningClick = {
                                showToolboxBadges = false
                                viewModel.openWorkspaceFolderSettings()
                            },
                            onModelPillClick = {
                                keyboardController?.hide()
                                focusManager.clearFocus()
                                if (!viewModel.isHubInstalled) {
                                    onInstallHubApp()
                                } else {
                                    showModelSheet = true
                                }
                            },
                            onCompressContext = { viewModel.compressActiveContext() },
                            onNewChatClick = { viewModel.startNewChat() },
                            isCloudAudioDegraded = viewModel.isCloudAudioDegraded,
                            hasLocalTts = viewModel.hasLocalTts,
                            hasLocalStt = viewModel.hasLocalStt,
                            isCloudModel = viewModel.selectedTextModel?.isCloud == true,
                            isCloudChecking = viewModel.selectedTextModel?.let {
                                it.classificationError?.startsWith("Connectivity check", ignoreCase = true) == true
                            } ?: false,
                            isCloudConnected = viewModel.selectedTextModel?.let { it.isAvailable && it.classificationError == null } ?: true,
                            onOpenSettings = { viewModel.openSettings() },
                            toolsWarning = viewModel.toolsWarningText,
                            showParkingToolsIcon = viewModel.showParkingToolsIcon,
                            onParkingSlotClick = { explainerSlot = it },
                            onOpenContextCapacity = { viewModel.openContextCapacityDialog() },
                            activeTheme = activeTheme,
                            showThemeSwitcher = showThemeSwitcher,
                            onSelectTheme = { viewModel.selectChatTheme(it) },
                            onShuffleTheme = { viewModel.shuffleChatTheme(activeTheme) },
                        )
                    },
                    bottomBar = {
                        Column(modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
                            val pendingApproval = viewModel.pendingApproval
                            val pendingAsk = viewModel.pendingAsk
                            val pendingWebChallenge = viewModel.pendingWebChallenge
                            var showingChallengeTakeover by remember(pendingWebChallenge) { mutableStateOf(false) }
                            if (pendingApproval != null) {
                                ToolApprovalCard(
                                    prompt = pendingApproval,
                                    onAllow = { viewModel.allowPending(forChat = false) },
                                    onAllowForChat = { viewModel.allowPending(forChat = true) },
                                    onAllowAlways = { viewModel.allowPendingAlways() },
                                    onDeny = { viewModel.denyPending(it) },
                                )
                            } else if (pendingAsk != null) {
                                AskUserCard(
                                    prompt = pendingAsk,
                                    onChoose = { viewModel.chooseAsk(it) },
                                )
                            } else if (pendingWebChallenge != null) {
                                WebChallengeCard(
                                    prompt = pendingWebChallenge,
                                    onTakeOver = { showingChallengeTakeover = true },
                                    onSkip = { viewModel.cancelWebChallenge() },
                                )
                                if (showingChallengeTakeover) {
                                    WebChallengeTakeoverDialog(
                                        prompt = pendingWebChallenge,
                                        onComplete = { finalUrl, html ->
                                            showingChallengeTakeover = false
                                            viewModel.completeWebChallenge(finalUrl, html)
                                        },
                                        onCancel = {
                                            showingChallengeTakeover = false
                                            viewModel.cancelWebChallenge()
                                        },
                                    )
                                }
                            }
                            val showComposer = viewModel.isHubInstalled &&
                                (viewModel.isLoadingModels || viewModel.availableModels.isNotEmpty())
                            if (showComposer) {
                                AnimatedVisibility(visible = viewModel.editingPromptNodeId != null) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 2.dp),
                                        contentAlignment = Alignment.CenterEnd,
                                    ) {
                                        Surface(
                                            onClick = { viewModel.cancelEditPrompt() },
                                            shape = RoundedCornerShape(16.dp),
                                            color = spoke.surfaceCardElevated,
                                            border = BorderStroke(1.dp, spoke.borderStrong),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Cancel edit",
                                                    tint = spoke.textPrimary,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Text(
                                                    text = "Cancel",
                                                    color = spoke.textPrimary,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                            }
                                        }
                                    }
                                }
                                ChatInputDock(
                                inputField = viewModel.composerField,
                                sttInitializing = viewModel.sttInitializing,
                                onInputFieldChange = { viewModel.updateComposerField(it) },
                                rmsLevel = viewModel.rmsLevel,
                                attachments = viewModel.pendingAttachments,
                                onRemoveAttachment = { id -> viewModel.removePendingAttachment(id) },
                                pendingQuotes = viewModel.pendingQuotes,
                                onAttachImageClick = {
                                    if (!viewModel.hasLocalVision) {
                                        viewModel.showMissingCapabilityDialog(
                                            Modality.VISION,
                                            "Image understanding requires a Multimodal or Vision model (e.g. Gemma 4 E2B or paired mmproj). No vision model is currently installed or selected.",
                                        )
                                    } else {
                                        onAttachImageClick()
                                    }
                                },
                                onTakePhotoClick = {
                                    if (!viewModel.hasLocalVision) {
                                        viewModel.showMissingCapabilityDialog(
                                            Modality.VISION,
                                            "Image understanding requires a Multimodal or Vision model (e.g. Gemma 4 E2B or paired mmproj). No vision model is currently installed or selected.",
                                        )
                                    } else {
                                        onTakePhotoClick()
                                    }
                                },
                                onAttachFileClick = onAttachFileClick,
                                onAttachVideoClick = onAttachVideoClick,
                                hasVideoModel = viewModel.hasVideoModel,
                                isListening = viewModel.isListening,
                                onMicClick = onMicClick,
                                isGenerating = viewModel.isGenerating,
                                replyInComposer = viewModel.pendingAsk != null,
                                onSendClick = {
                                    when (val send = AskUser.composerSend(viewModel.pendingAsk != null, viewModel.composerText)) {
                                        is ComposerDuringAsk.Answer -> {
                                            viewModel.updateComposerText("")
                                            viewModel.chooseAsk(send.text)
                                        }

                                        ComposerDuringAsk.Ignore -> Unit

                                        ComposerDuringAsk.NotAsking -> {
                                            val (persistedText, activeQuotes) = InlineQuoteCodec.toPersistedText(
                                                viewModel.composerField.text,
                                                viewModel.pendingQuotes,
                                            )
                                            val prompt = persistedText.trim()
                                            if (prompt.isNotBlank() || activeQuotes.isNotEmpty() || viewModel.pendingAttachments.isNotEmpty()) {
                                                if (viewModel.sendMessage(prompt, quotes = activeQuotes)) {
                                                    viewModel.updateComposerText("")
                                                }
                                            }
                                        }
                                    }
                                },
                                onStopClick = { viewModel.stopGeneration() },
                                hasLocalVision = viewModel.hasLocalVision,
                                isDictating = viewModel.isDictating,
                                isTranscribing = viewModel.isTranscribingDictation,
                                dictationElapsedMs = viewModel.dictationElapsedMs,
                                recordingCapSec = if (viewModel.isBatchStt) 30 else 0,
                                availableSkills = (viewModel.selectedTextModel?.isCloud != true).let { isLocal ->
                                    if (viewModel.skillsMasterMode.isActive(isLocal)) {
                                        viewModel.skills.filter { it.isActive(isLocal) }
                                    } else {
                                        emptyList()
                                    }
                                },
                                draftImageParams = viewModel.draftImageParams,
                                onOpenImageTuning = { showImageTuningSheet = true },
                                onClearDraftImageParams = { viewModel.updateDraftImageParams(null) },
                            )
                            }
                        }
                    },
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    containerColor = Color.Transparent,
                ) { innerPadding ->
                    val visibleMessages = visibleMessagesForEdit(
                        messages = viewModel.displayMessages,
                        editingNodeId = viewModel.editingPromptNodeId,
                    )
                    CompositionLocalProvider(
                        LocalClipboardManager provides interceptingClipboard,
                        LocalTextToolbar provides selectionToolbar,
                    ) {
                        SpokeSelectionToolbarPopup(selectionToolbar)
                        val scrollState = rememberScrollState()
                        val followingBottom = remember { mutableStateOf(true) }
                        val followMaxPx = remember { intArrayOf(-1) }
                        val activeSearchFocus = viewModel.activeSearchFocus
                        val pendingNodeScroll = viewModel.pendingNodeScroll
                        val nodeTopPositions = remember { mutableStateMapOf<String, Int>() }
                        val effectiveFollow = remember {
                            derivedStateOf {
                                followingBottom.value &&
                                    viewModel.pendingNodeScroll == null &&
                                    viewModel.activeSearchFocus == null
                            }
                        }
                        LaunchedEffect(activeSearchFocus?.nonce) {
                            if (activeSearchFocus != null) {
                                followingBottom.value = false
                            }
                        }
                        LaunchedEffect(pendingNodeScroll?.nonce) {
                            val request = pendingNodeScroll ?: return@LaunchedEffect
                            followingBottom.value = false
                            withFrameNanos { }
                            val target = withTimeoutOrNull(1_000L) {
                                snapshotFlow { nodeTopPositions[request.nodeId] to scrollState.maxValue }
                                    .first { (topY, max) -> topY != null && max != Int.MAX_VALUE }
                            }
                            if (target != null) {
                                val (topY, max) = target
                                scrollState.scrollTo(computeNodeTopScrollOffset(topY!!, max))
                            }
                            viewModel.consumeNodeScroll(request.nonce)
                        }
                        val messageCount = visibleMessages.size
                        var seenMessageCount by remember { mutableIntStateOf(-1) }
                        LaunchedEffect(messageCount) {
                            followingBottom.value = if (
                                viewModel.activeSearchFocus != null || viewModel.pendingNodeScroll != null
                            ) {
                                false
                            } else {
                                FollowStream.onMessageCount(
                                    followingBottom.value,
                                    seenMessageCount,
                                    messageCount,
                                )
                            }
                            seenMessageCount = messageCount
                        }
                        val streamFollow = remember(scrollState, followingBottom) {
                            object : NestedScrollConnection {
                                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                    // Positive y moves toward older turns and releases follow before the pin runs.
                                    if (isTranscriptGesture(source) &&
                                        FollowStream.gestureLeavesBottom(
                                            scrollState.value,
                                            scrollState.maxValue,
                                            available.y,
                                        )
                                    ) {
                                        followingBottom.value = false
                                    }
                                    return Offset.Zero
                                }

                                override fun onPostScroll(
                                    consumed: Offset,
                                    available: Offset,
                                    source: NestedScrollSource,
                                ): Offset {
                                    if (isTranscriptGesture(source)) {
                                        followingBottom.value = FollowStream.afterGesture(
                                            following = followingBottom.value,
                                            deltaY = consumed.y,
                                            offsetPx = scrollState.value,
                                            maxOffsetPx = scrollState.maxValue,
                                        )
                                    }
                                    return Offset.Zero
                                }
                            }
                        }
                        LaunchedEffect(followingBottom.value, messageCount) {
                            if (!followingBottom.value || messageCount == 0 || viewModel.pendingNodeScroll != null) {
                                return@LaunchedEffect
                            }
                            snapshotFlow { scrollState.maxValue }.collect { max ->
                                if (!FollowStream.shouldPin(followingBottom.value, grew = true)) return@collect
                                if (scrollState.value != max) {
                                    scrollState.scrollTo(max)
                                }
                            }
                        }

                        val imeInsets = WindowInsets.ime
                        val imeBottom = imeInsets.asPaddingValues().calculateBottomPadding()
                        LaunchedEffect(imeBottom) {
                            if (imeBottom > 0.dp &&
                                visibleMessages.isNotEmpty() &&
                                viewModel.activeSearchFocus == null &&
                                viewModel.pendingNodeScroll == null
                            ) {
                                followingBottom.value = true
                                scrollState.animateScrollTo(scrollState.maxValue)
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            // Nano / low-tier banner removed â€” Sample Chat works on Nano.
                            // Missing BindX banner or No Models banner or empty greeting state
                            var dismissedMissingHub by rememberSaveable { mutableStateOf(false) }
                            var dismissedMissingModels by rememberSaveable { mutableStateOf(false) }
                            LaunchedEffect(viewModel.isHubInstalled) {
                                if (viewModel.isHubInstalled) dismissedMissingHub = false
                            }
                            LaunchedEffect(viewModel.availableModels.size) {
                                if (viewModel.availableModels.isNotEmpty()) dismissedMissingModels = false
                            }
                            if (!viewModel.isHubInstalled && !dismissedMissingHub) {
                                SpokeMissingBindXView(
                                    onInstallBindX = onInstallHubApp,
                                    onUseWithoutIntelligence = { dismissedMissingHub = true },
                                )
                            } else if (
                                !viewModel.isLoadingModels &&
                                viewModel.availableModels.isEmpty() &&
                                viewModel.hubClient != null &&
                                !dismissedMissingModels
                            ) {
                                val isModelManagerInstalled = remember(viewModel.isHubInstalled) {
                                    runCatching {
                                        context.packageManager.getPackageInfo("org.bindx.manager", 0)
                                        true
                                    }.getOrDefault(false)
                                }
                                SpokeMissingModelsView(
                                    onOpenBindX = onOpenBindXApp,
                                    onOpenModelManager = onOpenModelManager,
                                    isModelManagerInstalled = isModelManagerInstalled,
                                    onCancel = { dismissedMissingModels = true },
                                )
                            } else if (visibleMessages.isEmpty()) {
                                if (viewModel.editingPromptNodeId != null) {
                                    Box(modifier = Modifier.fillMaxSize())
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        PersonalizedGreeting(
                                            greetingText = GreetingHelper.getUserGreeting(context),
                                            enabled = !viewModel.isGenerating,
                                            onSuggestionClick = { prompt -> viewModel.sendMessage(prompt) },
                                        )
                                    }
                                }
                            } else {
                                SelectionContainer(
                                    modifier = Modifier
                                        .fillMaxSize(),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .nestedScroll(streamFollow)
                                            .pinFollowGrowth(scrollState, effectiveFollow, followMaxPx)
                                            .verticalScrollWithIndicator(scrollState)
                                            .pointerInput(viewModel.conversationTree.sessionId) {
                                                awaitEachGesture {
                                                    awaitFirstDown(requireUnconsumed = false)
                                                    var cumulativeZoom = 1f
                                                    var triggered = false
                                                    do {
                                                        val event = awaitPointerEvent(pass = PointerEventPass.Main)
                                                        if (event.changes.count { it.pressed } >= 2 && event.changes.none { it.isConsumed }) {
                                                            val zoom = event.calculateZoom()
                                                            if (zoom != 1f) {
                                                                cumulativeZoom *= zoom
                                                                if (!triggered && viewModel.treeViewerTree == null && shouldOpenTreeOnPinch(cumulativeZoom)) {
                                                                    triggered = true
                                                                    viewModel.openTreeViewer(viewModel.conversationTree.sessionId)
                                                                }
                                                            }
                                                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                                                        }
                                                    } while (event.changes.any { it.pressed })
                                                }
                                            }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        val stableToolTitles = remember(viewModel.extraToolTitles) {
                                            StableToolTitles(viewModel.extraToolTitles)
                                        }
                                        val selectedTextModelId = viewModel.selectedTextModel?.id
                                        val selectedTextModelIsCloud = viewModel.selectedTextModel?.isCloud == true
                                        val onEditPromptCb = remember(viewModel) {
                                            { nodeId: String, _: String -> viewModel.beginEditPrompt(nodeId) }
                                        }
                                        val onSelectBranchCb = remember(viewModel) {
                                            { parentId: String?, index: Int -> viewModel.selectBranch(parentId, index) }
                                        }
                                        val onSpeakToggleCb = remember(viewModel) {
                                            { nodeId: String, text: String -> viewModel.toggleSpeakMessage(nodeId, text) }
                                        }
                                        val onSpeakRestartCb = remember(viewModel) {
                                            { nodeId: String, text: String -> viewModel.restartSpeakMessage(nodeId, text) }
                                        }
                                        val onRetryCb = remember(viewModel) {
                                            { aiNodeId: String -> viewModel.retryResponse(aiNodeId) }
                                        }
                                        val onMermaidErrorCb = remember(viewModel) {
                                            { nodeId: String, error: String -> viewModel.onMermaidRenderError(nodeId, error) }
                                        }
                                        val onRequestModalityCb = remember(viewModel, context) {
                                            { modality: String -> viewModel.requestModalityFromHub(modality, context) }
                                        }
                                        val onUndoMemoryCb = remember(viewModel) {
                                            { nodeId: String, roundId: String -> viewModel.undoMemory(nodeId, roundId) }
                                        }
                                        val onDismissThinkingWarningCb = remember(viewModel) {
                                            { nodeId: String -> viewModel.dismissThinkingWarning(nodeId) }
                                        }
                                        val onSuppressThinkingWarningCb = remember(viewModel) {
                                            { nodeId: String, modelId: String ->
                                                viewModel.suppressThinkingWarningForModel(nodeId, modelId)
                                            }
                                        }
                                        val onOpenSpeedModalCb = remember {
                                            { nodeId: String, text: String -> speedModalTarget = nodeId to text }
                                        }
                                        val onNodeTopPositionedCb = remember(nodeTopPositions) {
                                            { nodeId: String, topY: Int ->
                                                if (nodeTopPositions[nodeId] != topY) {
                                                    nodeTopPositions[nodeId] = topY
                                                }
                                            }
                                        }
                                        for (msg in visibleMessages) {
                                            key(msg.node.id) {
                                                DisposableEffect(msg.node.id) {
                                                    onDispose { nodeTopPositions.remove(msg.node.id) }
                                                }
                                                val isLocalTurn = if (msg.node.isGenerating) {
                                                    !msg.node.isCloudTurn && !selectedTextModelIsCloud
                                                } else {
                                                    !(msg.node.isCloudTurn || msg.node.apiTimings)
                                                }
                                                val isTtsTarget = viewModel.ttsPlayingNodeId == msg.node.id
                                                SkippableChatMessageRow(
                                                    stableItem = StableDisplayMessage(msg),
                                                    selectedTextModelId = selectedTextModelId,
                                                    ttsPlaybackState = if (isTtsTarget) viewModel.ttsPlaybackState else org.bindx.chat.audio.TtsPlaybackState.IDLE,
                                                    ttsPlayingNodeId = if (isTtsTarget) viewModel.ttsPlayingNodeId else null,
                                                    activeTtsSpeed = if (isTtsTarget) viewModel.activeTtsSpeed else 1.0f,
                                                    memoryUndoTick = viewModel.memoryUndoTick,
                                                    showMetrics = viewModel.showMetrics,
                                                    verboseTranscript = viewModel.verboseTranscript.isActive(isLocalTurn),
                                                    expandThinking = viewModel.expandThinking.isActive(isLocalTurn),
                                                    stableToolTitles = stableToolTitles,
                                                    stableSearchFocus = StableSearchFocus(
                                                        activeSearchFocus?.takeIf { it.nodeId == msg.node.id },
                                                    ),
                                                    onEditPrompt = onEditPromptCb,
                                                    onSelectBranch = onSelectBranchCb,
                                                    onSpeakToggle = onSpeakToggleCb,
                                                    onSpeakRestart = onSpeakRestartCb,
                                                    onOpenSpeedModal = onOpenSpeedModalCb,
                                                    onRetry = onRetryCb,
                                                    onMermaidError = onMermaidErrorCb,
                                                    onRequestModality = onRequestModalityCb,
                                                    onUndoMemory = onUndoMemoryCb,
                                                    onDismissThinkingWarning = onDismissThinkingWarningCb,
                                                    onSuppressThinkingWarning = onSuppressThinkingWarningCb,
                                                    onNodeTopPositioned = onNodeTopPositionedCb,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val activeExplainerSlot = explainerSlot
                if (activeExplainerSlot != null) {
                    ModalityExplainerDialog(
                        selectedSlot = activeExplainerSlot,
                        allSlots = parkingSlots,
                        onDismiss = { explainerSlot = null },
                    )
                }

                if (viewModel.showImageSlashHelpDialog) {
                    ImageSlashHelpDialog(onDismiss = { viewModel.showImageSlashHelpDialog = false })
                }

                if (showImageTuningSheet) {
                    ImageTuningSheet(
                        initial = viewModel.draftImageParams,
                        onDismiss = { showImageTuningSheet = false },
                        onApply = { params ->
                            viewModel.updateDraftImageParams(params)
                            showImageTuningSheet = false
                        },
                    )
                }

                if (showModelSheet) {
                    val models = viewModel.availableModels
                    val slot = pickingSlot
                    if (slot == null) {
                        PipelinePanel(
                            textModel = viewModel.selectedTextModel,
                            visionModel = viewModel.selectedVisionModel,
                            sttModel = viewModel.selectedSttModel,
                            ttsModel = if (viewModel.preferredTtsVoice == SpeechInCatalog.PLATFORM_TTS_ID) {
                                SpeechInCatalog.platformTtsOption()
                            } else {
                                models.find { voice ->
                                    val id = viewModel.preferredTtsVoice
                                    id != null && (voice.id.equals(id, ignoreCase = true) || voice.name.equals(id, ignoreCase = true))
                                } ?: models.find { ConversationEngine.canSpeak(it) && !SpeechInCatalog.isPlatformRow(it) }
                            },
                            imageModel = viewModel.selectedImageGenModel,
                            visionLinked = viewModel.visionLinked,
                            sttLinked = viewModel.sttLinked,
                            ttsLinked = viewModel.ttsLinked,
                            onPick = { pickingSlot = it },
                            onDismiss = {
                                pickingSlot = null
                                showModelSheet = false
                            },
                            showDictationAudioToggle = viewModel.selectedTextModel?.let { ConversationEngine.canLinkSpeechIn(it) } == true,
                            includeDictationAudio = viewModel.includeDictationAudio,
                            onIncludeDictationAudioChange = { viewModel.updateIncludeDictationAudio(it) },
                            onTtsOptions = { ttsOptionsModel = it },
                            onTextOptions = { textOptionsModel = it },
                        )
                    } else {
                        val center = viewModel.selectedTextModel
                        val includedId = remember(slot, center) {
                            when (slot) {
                                PipelineSlot.VISION -> center?.takeIf { ConversationEngine.seesImages(it) }?.id
                                PipelineSlot.STT -> center?.takeIf { ConversationEngine.canLinkSpeechIn(it) }?.id
                                PipelineSlot.TTS -> center?.takeIf { ConversationEngine.canLinkSpeechOut(it) }?.id
                                else -> null
                            }
                        }
                        val choices = remember(slot, models.toList(), center, includedId) {
                            when (slot) {
                                PipelineSlot.TTS ->
                                    ConversationEngine.speechOutChoices(models, center) + listOf(SpeechInCatalog.platformTtsOption())

                                PipelineSlot.STT ->
                                    ConversationEngine.speechInChoices(models, center) + listOf(SpeechInCatalog.platformSttOption())

                                else -> models.filter { model ->
                                    when (slot) {
                                        PipelineSlot.TEXT -> ConversationEngine.isAllInOne(model) || ConversationEngine.isTextOnly(model)

                                        PipelineSlot.VISION -> ConversationEngine.isVisionCapable(model)

                                        PipelineSlot.STT -> false

                                        PipelineSlot.TTS -> false

                                        PipelineSlot.IMAGE_GEN ->
                                            model.modality == Modality.TEXT_TO_IMAGE ||
                                                model.modalitiesCsv.split(',', ';', '|').any {
                                                    it.trim().equals(Modality.TEXT_TO_IMAGE, ignoreCase = true)
                                                }
                                    }
                                }.let { filtered ->
                                    val native = includedId?.let { id -> filtered.find { it.id == id } }
                                    if (native == null) filtered else listOf(native) + filtered.filter { it.id != native.id }
                                }
                            }
                        }
                        val selectedId = when (slot) {
                            PipelineSlot.TEXT -> viewModel.selectedTextModelId

                            PipelineSlot.VISION -> if (viewModel.visionLinked) includedId else viewModel.selectedVisionModelId

                            PipelineSlot.STT -> if (viewModel.sttLinked) includedId else viewModel.selectedSttModelId

                            PipelineSlot.TTS ->
                                if (viewModel.ttsLinked) {
                                    includedId
                                } else {
                                    viewModel.preferredTtsVoice
                                        ?: if (choices.any { ConversationEngine.canSpeak(it) && !SpeechInCatalog.isPlatformRow(it) }) {
                                            null
                                        } else {
                                            SpeechInCatalog.PLATFORM_TTS_ID
                                        }
                                }

                            PipelineSlot.IMAGE_GEN -> viewModel.selectedImageGenModelId
                        }
                        val currentTtsId = if (viewModel.ttsLinked) {
                            viewModel.selectedTextModel?.id
                        } else {
                            viewModel.preferredTtsVoice
                        }
                        val currentSttId = if (viewModel.sttLinked) {
                            viewModel.selectedTextModel?.id
                        } else {
                            viewModel.selectedSttModelId
                        }
                        val currentVisionId = if (viewModel.visionLinked) {
                            viewModel.selectedTextModel?.id
                        } else {
                            viewModel.selectedVisionModelId
                        }
                        PipelinePickList(
                            title = when (slot) {
                                PipelineSlot.TEXT -> "Text engine"
                                PipelineSlot.VISION -> "Vision"
                                PipelineSlot.STT -> "Speech in"
                                PipelineSlot.TTS -> "Speech out"
                                PipelineSlot.IMAGE_GEN -> "Image generation"
                            },
                            models = choices,
                            selectedId = selectedId,
                            outlineColor = pipelineSlotOutline(slot),
                            includedModelId = includedId,
                            activeModality = org.bindx.chat.ui.components.pipelineSlotParkingModality(slot),
                            referenceTextModel = center,
                            selectedTtsModelId = currentTtsId,
                            selectedSttModelId = currentSttId,
                            selectedVisionModelId = currentVisionId,
                            sttLinked = viewModel.sttLinked,
                            visionLinked = viewModel.visionLinked,
                            speechLinked = viewModel.ttsLinked,
                            onSelect = { model ->
                                when (slot) {
                                    PipelineSlot.TEXT -> viewModel.selectTextModel(model)

                                    PipelineSlot.VISION -> {
                                        if (center != null && model.id == center.id && ConversationEngine.seesImages(center)) {
                                            viewModel.setVisionLinked(true)
                                        } else {
                                            if (viewModel.visionLinked) viewModel.setVisionLinked(false)
                                            viewModel.selectVisionModel(model)
                                        }
                                    }

                                    PipelineSlot.STT -> {
                                        val centerModel = viewModel.selectedTextModel
                                        if (centerModel != null && model.id == centerModel.id && ConversationEngine.canLinkSpeechIn(centerModel)) {
                                            viewModel.setSttLinked(true)
                                        } else {
                                            viewModel.setSttLinked(false)
                                            viewModel.selectSttModel(model)
                                        }
                                    }

                                    PipelineSlot.TTS -> {
                                        val centerModel = viewModel.selectedTextModel
                                        if (centerModel != null && model.id == centerModel.id && ConversationEngine.canLinkSpeechOut(centerModel)) {
                                            viewModel.setTtsLinked(true)
                                        } else {
                                            viewModel.setTtsLinked(false)
                                            viewModel.setTtsVoice(model.id)
                                        }
                                    }

                                    PipelineSlot.IMAGE_GEN -> viewModel.selectImageGenModel(model)
                                }
                                pickingSlot = null
                            },
                            onDismiss = { pickingSlot = null },
                        )
                    }
                }

                val ttsTarget = ttsOptionsModel
                if (ttsTarget != null) {
                    val isPhonon = ttsTarget.id.contains("phonon", ignoreCase = true) || ttsTarget.name.contains("phonon", ignoreCase = true)
                    val isMixedCapable = ConversationEngine.supportsMixedAudio(ttsTarget)
                    TtsOptionsDialog(
                        context = context,
                        modelId = ttsTarget.id,
                        modelDisplayName = ttsTarget.name,
                        availableVoicePrompts = if (isMixedCapable) {
                            org.bindx.chat.audio.Lfm3Voices.CHOICES
                        } else {
                            ttsTarget.voices.ifEmpty { listOf("Default (US)") }
                        },
                        isPhononModel = isPhonon,
                        supportsMixedAudio = isMixedCapable,
                        onDismiss = {
                            ttsOptionsModel = null
                            viewModel.refreshSavedTtsSpeed()
                            viewModel.scheduleModelPreload(force = true)
                        },
                    )
                }

                val activeSpeedTarget = speedModalTarget
                if (activeSpeedTarget != null) {
                    PlaybackSpeedModal(
                        initialSpeed = viewModel.savedTtsSpeed,
                        isAutoSpeakCapped = viewModel.isAutoSpeakSpeedCapped,
                        isAutoSpeakStreaming = viewModel.isAutoSpeakStreaming,
                        onSpeedChanged = { newSpeed ->
                            viewModel.updateTtsSpeed(newSpeed)
                        },
                        onDismiss = { speedModalTarget = null },
                    )
                }

                val textTarget = textOptionsModel
                if (textTarget != null) {
                    val liveTarget = viewModel.availableModels.find { it.id == textTarget.id } ?: textTarget
                    org.bindx.chat.ui.components.ThinkingOptionsDialog(
                        context = context,
                        modelId = liveTarget.id,
                        modelDisplayName = liveTarget.name,
                        supportedReasoningEfforts = liveTarget.supportedReasoningEfforts,
                        onDismiss = { textOptionsModel = null },
                    )
                }

                val videoPrompt = viewModel.videoPromptRequest
                if (videoPrompt != null) {
                    val activeCtx = viewModel.selectedVisionModel?.contextWindow ?: viewModel.selectedTextModel?.contextWindow ?: 0
                    val maxFrames = org.bindx.runtime.common.attachment.VideoSamplingConfig.maxFramesForContext(activeCtx)
                    org.bindx.runtime.common.ui.chat.VideoSamplingSheet(
                        videoName = videoPrompt.name,
                        durationMs = videoPrompt.durationMs,
                        maxVideoFrames = maxFrames,
                        onApply = { config ->
                            viewModel.applyVideoConfig(videoPrompt.uri, videoPrompt.name, config)
                        },
                        onDismiss = {
                            viewModel.clearVideoPrompt()
                        },
                    )
                }

                // Live Continuous Voice Mode Overlay
                if (viewModel.showVoiceOverlay) {
                    LiveVoiceOverlay(
                        voiceState = viewModel.voiceState,
                        rmsLevel = viewModel.rmsLevel,
                        userTranscript = viewModel.userVoiceTranscript,
                        aiTranscript = viewModel.aiVoiceTranscript,
                        workingHint = viewModel.voiceWorkingHint,
                        onStopVoiceMode = { viewModel.stopVoiceMode() },
                        onInterruptPlayback = { viewModel.interruptVoicePlayback() },
                        modelName = viewModel.currentModelName,
                        isConnected = viewModel.hubClient != null,
                        contextUsedTokens = viewModel.liveContextTokens,
                        contextMaxTokens = viewModel.effectiveContextWindow,
                        onAttachCamera = onTakePhotoClick,
                        onAttachDocument = onAttachFileClick,
                        attachedNames = viewModel.pendingAttachments.map { it.name },
                        onToggleMic = { viewModel.toggleVoiceMic() },
                        isCloudAudioDegraded = viewModel.isCloudAudioDegraded,
                        hasLocalTts = viewModel.hasLocalTts,
                        hasLocalStt = viewModel.hasLocalStt,
                        onOpenSettings = {
                            viewModel.stopVoiceMode()
                            viewModel.openSettings()
                        },
                    )
                }

                // Full-screen settings.
                if (viewModel.showSettingsSheet) {
                    val textModel = viewModel.selectedTextModel
                    ChatSettingsSheet(
                        showMetrics = viewModel.showMetrics,
                        onShowMetricsChange = { viewModel.updateMetrics(it) },
                        backgroundAnimations = viewModel.backgroundAnimations,
                        onBackgroundAnimationsChange = { viewModel.updateBackgroundAnimations(it) },
                        activeTheme = activeTheme,
                        onSelectTheme = { viewModel.selectChatTheme(it) },
                        onShuffleTheme = { viewModel.shuffleChatTheme(activeTheme) },
                        compactCodeBlocks = viewModel.compactCodeBlocks,
                        onCompactCodeBlocksChange = { viewModel.updateCompactCodeBlocks(it) },
                        codeBlockThemeMode = viewModel.codeBlockThemeMode,
                        onCodeBlockThemeModeChange = { viewModel.updateCodeBlockThemeMode(it) },
                        allowWebInCodePreview = viewModel.allowWebInCodePreview,
                        onAllowWebInCodePreviewChange = { viewModel.updateAllowWebInCodePreview(it) },
                        autoCompress = viewModel.autoCompress,
                        onAutoCompressChange = { viewModel.updateAutoCompress(it) },
                        compactionPrompt = viewModel.compactionPrompt,
                        onCompactionPromptChange = { viewModel.updateCompactionPrompt(it) },
                        preservedSteps = viewModel.preservedSteps,
                        onPreservedStepsChange = { viewModel.updatePreservedSteps(it) },
                        includeTime = viewModel.includeTime,
                        onIncludeTimeChange = { viewModel.updateIncludeTime(it) },
                        autoNameChats = viewModel.autoNameChats,
                        onAutoNameChatsChange = { viewModel.updateAutoNameChats(it) },
                        finishInBackground = viewModel.finishInBackground,
                        onFinishInBackgroundChange = { viewModel.updateFinishInBackground(it) },
                        preservePriorThinkingMode = viewModel.preservePriorThinkingMode,
                        onPreservePriorThinkingModeChange = { viewModel.updatePreservePriorThinkingMode(it) },
                        onExportBackup = { uri ->
                            scope.launch {
                                viewModel.exportChatBackup(uri)
                                    .onSuccess { res ->
                                        android.widget.Toast.makeText(
                                            context,
                                            "Exported ${res.sessionCount} chats (${res.attachmentCount} attachments)",
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    }
                                    .onFailure { err ->
                                        android.widget.Toast.makeText(
                                            context,
                                            "Backup failed: ${err.message ?: "unknown error"}",
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    }
                            }
                        },
                        onRestoreBackup = { uri ->
                            scope.launch {
                                viewModel.restoreChatBackup(uri)
                                    .onSuccess { res ->
                                        val suffix = if (res.renamedCount > 0) " (${res.renamedCount} renamed)" else ""
                                        android.widget.Toast.makeText(
                                            context,
                                            "Restored ${res.restoredCount} chats$suffix",
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    }
                                    .onFailure { err ->
                                        android.widget.Toast.makeText(
                                            context,
                                            "Restore failed: ${err.message ?: "invalid archive"}",
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                    }
                            }
                        },
                        visionLocalTokenBudget = viewModel.visionLocalTokenBudget,
                        onVisionLocalTokenBudgetChange = { viewModel.updateVisionLocalTokenBudget(it) },
                        visionCloudMaxEdge = viewModel.visionCloudMaxEdge,
                        onVisionCloudMaxEdgeChange = { viewModel.updateVisionCloudMaxEdge(it) },
                        verboseTranscript = viewModel.verboseTranscript,
                        onVerboseTranscriptChange = { viewModel.updateVerboseTranscript(it) },
                        expandThinking = viewModel.expandThinking,
                        onExpandThinkingChange = { viewModel.updateExpandThinking(it) },
                        hasWebApiEndpoints = viewModel.hasWebApiEndpoints,
                        systemPrompt = viewModel.customSystemPrompt,
                        onSystemPromptChange = { viewModel.updateCustomSystemPrompt(it) },
                        personaPresets = viewModel.personaPresets,
                        onAddPersona = { name, prompt -> viewModel.addPersonaPreset(name, prompt) },
                        onUpdatePersona = { id, name, prompt -> viewModel.updatePersonaPreset(id, name, prompt) },
                        onDeletePersona = { id -> viewModel.deletePersonaPreset(id) },
                        warnCloudSpeechFallback = viewModel.warnCloudSpeechFallback,
                        onWarnCloudSpeechFallbackChange = { viewModel.setWarnCloudSpeechFallbackSetting(it) },
                        toolSettings = viewModel.toolSettings,
                        onToolSettingsChange = { viewModel.updateToolSettings(it) },
                        toolsSupported = viewModel.toolsSupported,
                        toolsUnsupportedReason = viewModel.toolsUnsupportedReason,
                        onReadRememberedFacts = { viewModel.readRememberedFacts() },
                        onWriteRememberedFacts = { viewModel.writeRememberedFacts(it) },
                        onChooseWorkspace = onChooseWorkspace,
                        onClearWorkspace = { viewModel.clearWorkspace() },
                        modelLoaded = textModel != null,
                        activeModelName = textModel?.name,
                        contextTokens = textModel?.contextWindow ?: 0,
                        localModel = textModel != null && !textModel.isCloud,
                        factsInPrompt = viewModel.factsInPrompt,
                        pictures = PictureTools.availability(
                            viewModel.availableModels,
                            textModel,
                            viewModel.selectedVisionModelId,
                        ),
                        documentsInChat = viewModel.chatHasCachedDocument(),
                        skills = viewModel.skills,
                        skillsMaster = viewModel.skillsMaster,
                        onSkillsMasterChange = { viewModel.updateSkillsMaster(it) },
                        onToggleSkill = { id, on -> viewModel.toggleSkill(id, on) },
                        skillsMasterMode = viewModel.skillsMasterMode,
                        onSkillsMasterModeChange = { viewModel.updateSkillsMasterMode(it) },
                        onToggleSkillMode = { id, mode -> viewModel.toggleSkillMode(id, mode) },
                        onAddSkill = { n, d, b, f -> viewModel.addSkill(n, d, b, folderFileName = f) },
                        onEditSkill = { id, n, d, b, f -> viewModel.editSkill(id, n, d, b, folderFileName = f) },
                        onImportFolderSkills = { files -> viewModel.importFolderSkills(files) },
                        onRemoveSkill = { id -> viewModel.removeSkill(id) },
                        mcpServers = viewModel.mcpServers,
                        mcpStates = viewModel.mcpStates,
                        onAddMcpServer = { name, url, headers, allowSelfSigned ->
                            viewModel.addMcpServer(name, url, headers, allowSelfSigned)
                        },
                        onUpdateMcpServer = { id, name, url, headers, allowSelfSigned ->
                            viewModel.updateMcpServer(id, name, url, headers, allowSelfSigned)
                        },
                        onRemoveMcpServer = { id -> viewModel.removeMcpServer(id) },
                        onConnectMcpServer = { id -> viewModel.connectMcpServer(id) },
                        onDisconnectMcpServer = { id -> viewModel.disconnectMcpServer(id) },
                        onToggleMcpTool = { serverId, remoteName, enabled ->
                            viewModel.toggleMcpTool(serverId, remoteName, enabled)
                        },
                        onToggleAllMcpTools = { serverId, enabled ->
                            viewModel.toggleAllMcpTools(serverId, enabled)
                        },
                        onToggleMcpToolMode = { serverId, remoteName, mode ->
                            viewModel.toggleMcpToolMode(serverId, remoteName, mode)
                        },
                        onToggleAllMcpToolsMode = { serverId, mode ->
                            viewModel.toggleAllMcpToolsMode(serverId, mode)
                        },
                        platformTools = viewModel.platformTools,
                        platformToolModes = viewModel.platformToolModes,
                        platformToolOptions = viewModel.platformToolOptions,
                        onTogglePlatformToolMode = { toolName, mode ->
                            viewModel.togglePlatformToolMode(toolName, mode)
                        },
                        onSetPlatformToolOption = { toolName, key, value ->
                            viewModel.setPlatformToolOption(toolName, key, value)
                        },
                        onRefreshPlatformTools = { viewModel.refreshPlatformTools() },
                        initialTab = viewModel.settingsInitialTab,
                        highlightChooseWorkspace = viewModel.highlightChooseWorkspace,
                        onClearWorkspaceHighlight = { viewModel.clearWorkspaceHighlight() },
                        onDismiss = { viewModel.closeSettings() },
                    )
                }

                if (showToolboxWebExplainer) {
                    WebAccessExplainerDialog(
                        onEnable = {
                            showToolboxWebExplainer = false
                            val localModel = viewModel.selectedTextModel?.isCloud != true
                            viewModel.updateToolSettings(
                                SpokeTools.withQuickCategoryToggle(
                                    viewModel.toolSettings,
                                    org.bindx.chat.tools.ToolboxCategory.WEB,
                                    localModel = localModel,
                                ).copy(webAccessExplained = true),
                            )
                        },
                        onDismiss = { showToolboxWebExplainer = false },
                    )
                }

                // SPOKE-16.2: Web access explainer confirmation requested via Spoke Settings skill.
                if (viewModel.pendingWebAccessExplainer) {
                    WebAccessExplainerDialog(
                        onEnable = { viewModel.resolveWebAccessExplainer(true) },
                        onDismiss = { viewModel.resolveWebAccessExplainer(false) },
                    )
                }

                // Audio Privacy Degradation Disclosure Dialog
                if (viewModel.showPrivacyDegradationDialog) {
                    PrivacyDegradationDialog(
                        hasLocalTts = viewModel.hasLocalTts,
                        hasLocalStt = viewModel.hasLocalStt,
                        onAccept = { dontAskAgain ->
                            viewModel.acceptPrivacyDegradation(dontAskAgain)
                        },
                        onUpgradeInHub = {
                            viewModel.openBindXForAudioUpgrade()
                        },
                        onDismiss = {
                            viewModel.dismissPrivacyDegradation()
                        },
                    )
                }

                // ENG-16.3.5: Spoke Context Capacity modal with RAM impact & Grow-To-Ceiling
                if (viewModel.showContextCapacityDialog) {
                    val textModel = viewModel.selectedTextModel
                    SpokeContextCapacityDialog(
                        usedTokens = viewModel.liveContextTokens,
                        effectiveWindow = viewModel.effectiveContextWindow,
                        modelName = viewModel.currentModelName.substringBefore(" ("),
                        model = textModel,
                        tuning = viewModel.contextTuningSnapshot?.takeIf { textModel == null || it.modelId == textModel.id },
                        isLoadingTuning = viewModel.isLoadingContextTuning,
                        isSavingTuning = viewModel.isSavingContextTuning,
                        onCompressContext = { viewModel.compressActiveContext() },
                        onSaveTuning = { ctx, grow -> viewModel.saveContextCapacity(ctx, grow) },
                        onDismiss = { viewModel.dismissContextCapacityDialog() },
                        onTuneInBindX = textModel?.takeIf { it.id.isNotBlank() }?.let { model ->
                            { BindXClient.openModelTuning(context, model.id) }
                        },
                        breakdown = viewModel.contextBreakdown(),
                    )
                }

                // Missing Capability Wishlist Dialog
                val missingMod = viewModel.missingCapabilityModality
                val missingReason = viewModel.missingCapabilityReason
                if (missingMod != null && missingReason != null) {
                    MissingCapabilityDialog(
                        modality = missingMod,
                        reason = missingReason,
                        isManagerInstalled = viewModel.isManagerInstalled(context),
                        onDownloadModel = {
                            viewModel.dismissMissingCapabilityDialog()
                            viewModel.downloadModelFromManager(missingMod, context)
                        },
                        onAddToWishlist = {
                            viewModel.dismissMissingCapabilityDialog()
                            viewModel.requestModalityFromHub(missingMod, context)
                        },
                        onDismiss = { viewModel.dismissMissingCapabilityDialog() },
                    )
                }

                // IMG-02.8: Activity-hosted fullscreen image overlay (not Dialog).
                // Same window as ChatInputDock, so WindowInsets.navigationBars is non-zero.
                val fullscreenRequest = fullscreenHost.request
                if (fullscreenRequest != null) {
                    FullscreenImageViewer(
                        bitmap = fullscreenRequest.bitmap,
                        alt = fullscreenRequest.alt,
                        specs = fullscreenRequest.specs,
                        onDismiss = { fullscreenHost.dismiss() },
                        onSave = {
                            ImageActionHelper.saveBitmapToGallery(
                                context,
                                fullscreenRequest.bitmap,
                                fullscreenRequest.alt,
                            )
                        },
                        onCopy = {
                            ImageActionHelper.copyBitmapToClipboard(context, fullscreenRequest.bitmap)
                        },
                    )
                }

                // SPOKE-02.13: Activity-hosted fullscreen Mermaid pan/zoom overlay.
                val fullscreenMermaidSource = fullscreenMermaidHost.source
                if (fullscreenMermaidSource != null) {
                    FullscreenMermaidViewer(
                        source = fullscreenMermaidSource,
                        onDismiss = { fullscreenMermaidHost.dismiss() },
                    )
                }

                // SPOKE-02.10: Activity-hosted fullscreen HTML & Canvas preview overlay.
                val fullscreenHtmlSource = fullscreenHtmlHost.source
                if (fullscreenHtmlSource != null) {
                    FullscreenHtmlPreviewViewer(
                        source = fullscreenHtmlSource,
                        revisions = fullscreenHtmlHost.revisions,
                        initialIndex = fullscreenHtmlHost.initialIndex,
                        onDismiss = { fullscreenHtmlHost.dismiss() },
                    )
                }

                // Activity-hosted fullscreen code block viewer overlay.
                val fullscreenCodeReq = fullscreenCodeHost.request
                if (fullscreenCodeReq != null) {
                    FullscreenCodeViewer(
                        language = fullscreenCodeReq.language,
                        code = fullscreenCodeReq.code,
                        onDismiss = { fullscreenCodeHost.dismiss() },
                    )
                }

                // Activity-hosted conversation tree overlay so WindowInsets.systemBars is non-zero.
                val treeToView = viewModel.treeViewerTree
                if (treeToView != null) {
                    ConversationTreeSheet(
                        tree = treeToView,
                        refreshTick = viewModel.treeViewerRefreshTick,
                        onDismiss = { viewModel.closeTreeViewer() },
                        onSwitchToNode = { nodeId -> viewModel.switchTreeNode(nodeId) },
                        onRenameBranch = { nodeId, name -> viewModel.renameTreeBranch(nodeId, name) },
                        onTogglePinBranch = { nodeId -> viewModel.togglePinTreeBranch(nodeId) },
                        onPruneChildren = { nodeId -> viewModel.pruneTreeChildren(nodeId) },
                        onDeleteBranch = { nodeId -> viewModel.deleteTreeBranch(nodeId) },
                    )
                }
                }
            }
        }
    } // CompositionLocalProvider LocalFullscreenImageHost & LocalFullscreenMermaidHost
}

private fun isTranscriptGesture(source: NestedScrollSource): Boolean = source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect

@Composable
private fun PlaybackSpeedModal(
    initialSpeed: Float,
    isAutoSpeakCapped: Boolean,
    isAutoSpeakStreaming: Boolean,
    onSpeedChanged: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    var speed by remember(initialSpeed) {
        mutableFloatStateOf(TtsRuleOptions.clampSpeed(initialSpeed))
    }
    var attemptedAboveCap by remember { mutableStateOf(false) }
    val capActive = isAutoSpeakStreaming || isAutoSpeakCapped
    val aboveCap = capActive && speed > TtsRuleOptions.DEFAULT_SPEED
    val spoke = LocalSpokeColors.current
    val accentGreen = spoke.accentGreen
    val capAmber = spoke.accentAmber
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = spoke.surfaceOverlay,
            border = BorderStroke(1.dp, spoke.borderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Playback Speed",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = spoke.textPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (aboveCap) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = capAmber.copy(alpha = 0.18f),
                            ) {
                                Text(
                                    text = "1x live",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = capAmber,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = TtsRuleOptions.formatSpeedLabel(speed),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (aboveCap) capAmber else accentGreen,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (capActive) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp)
                                .height(16.dp),
                        ) {
                            val capFraction = (TtsRuleOptions.DEFAULT_SPEED - TtsRuleOptions.MIN_SPEED) /
                                (TtsRuleOptions.MAX_SPEED - TtsRuleOptions.MIN_SPEED)
                            val capX = size.width * capFraction
                            val barHeight = 4.dp.toPx()
                            val barY = (size.height - barHeight) / 2f
                            drawRoundRect(
                                color = capAmber.copy(alpha = 0.22f),
                                topLeft = Offset(capX, barY),
                                size = Size(size.width - capX, barHeight),
                                cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f),
                            )
                            val tickWidth = 2.dp.toPx()
                            val tickHeight = 14.dp.toPx()
                            drawRoundRect(
                                color = capAmber.copy(alpha = 0.85f),
                                topLeft = Offset(capX - tickWidth / 2f, (size.height - tickHeight) / 2f),
                                size = Size(tickWidth, tickHeight),
                                cornerRadius = CornerRadius(tickWidth / 2f, tickWidth / 2f),
                            )
                        }
                    }

                    Slider(
                        value = speed,
                        onValueChange = { raw ->
                            val quantized = TtsRuleOptions.quantizeSpeed(raw)
                            if (capActive && quantized > TtsRuleOptions.DEFAULT_SPEED) {
                                attemptedAboveCap = true
                            }
                            speed = quantized
                            onSpeedChanged(quantized)
                        },
                        valueRange = TtsRuleOptions.MIN_SPEED..TtsRuleOptions.MAX_SPEED,
                        steps = 29,
                        colors = SliderDefaults.colors(
                            thumbColor = if (aboveCap) capAmber else accentGreen,
                            activeTrackColor = if (aboveCap) capAmber else accentGreen,
                            inactiveTrackColor = spoke.borderSubtle,
                            activeTickColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                PlaybackSpeedScaleLabels(
                    modifier = Modifier.fillMaxWidth(),
                    fontSize = 11.sp,
                    defaultLabel = if (capActive) "1x (cap)" else "1x",
                    defaultColor = if (capActive) capAmber.copy(alpha = 0.85f) else spoke.textMuted,
                )

                if (aboveCap || (capActive && attemptedAboveCap)) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Applies after generation",
                        fontSize = 11.sp,
                        color = spoke.textSecondary,
                    )
                } else if (capActive) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "1x cap while generating",
                        fontSize = 11.sp,
                        color = spoke.textMuted,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            speed = TtsRuleOptions.DEFAULT_SPEED
                            onSpeedChanged(TtsRuleOptions.DEFAULT_SPEED)
                        },
                    ) {
                        Text("Reset 1x", color = spoke.textMuted)
                    }
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = accentGreen),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            "Done",
                            color = if (spoke.isDark) Color.Black else spoke.textOnAccent,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Immutable
private data class StableDisplayMessage(val item: DisplayMessage)

@Immutable
private data class StableToolTitles(val map: Map<String, String>)

@Immutable
private data class StableSearchFocus(val focus: org.bindx.chat.data.SearchHitFocus?)

@Composable
private fun SkippableChatMessageRow(
    stableItem: StableDisplayMessage,
    selectedTextModelId: String?,
    ttsPlaybackState: org.bindx.chat.audio.TtsPlaybackState,
    ttsPlayingNodeId: String?,
    activeTtsSpeed: Float,
    memoryUndoTick: Int,
    showMetrics: Boolean,
    verboseTranscript: Boolean,
    expandThinking: Boolean,
    stableToolTitles: StableToolTitles,
    stableSearchFocus: StableSearchFocus,
    onEditPrompt: (String, String) -> Unit,
    onSelectBranch: (String?, Int) -> Unit,
    onSpeakToggle: (String, String) -> Unit,
    onSpeakRestart: (String, String) -> Unit,
    onOpenSpeedModal: (String, String) -> Unit,
    onRetry: (String) -> Unit,
    onMermaidError: (String, String) -> Unit,
    onRequestModality: (String) -> Unit,
    onUndoMemory: (String, String) -> Unit,
    onDismissThinkingWarning: (String) -> Unit,
    onSuppressThinkingWarning: (String, String) -> Unit,
    onNodeTopPositioned: (String, Int) -> Unit,
) {
    val context = LocalContext.current
    val msg = stableItem.item
    val nodeId = msg.node.id
    val onUndoMemoryForNode = remember(nodeId, onUndoMemory) {
        { roundId: String -> onUndoMemory(nodeId, roundId) }
    }
    val onAdjustMaxTokensForModel = remember(context, selectedTextModelId) {
        selectedTextModelId?.let { modelId ->
            { BindXClient.openModelTuning(context, modelId, BindXClient.TUNE_FOCUS_MAX_TOKENS) }
        }
    }
    val onDisableThinkingForModel = remember(context, selectedTextModelId) {
        selectedTextModelId?.let { modelId ->
            { BindXClient.openModelTuning(context, modelId, BindXClient.TUNE_FOCUS_THINKING) }
        }
    }
    val onDismissThinkingForNode = remember(nodeId, onDismissThinkingWarning) {
        { onDismissThinkingWarning(nodeId) }
    }
    val onSuppressThinkingForModel = remember(nodeId, selectedTextModelId, onSuppressThinkingWarning) {
        selectedTextModelId?.let { modelId ->
            { onSuppressThinkingWarning(nodeId, modelId) }
        }
    }
    ChatMessageItem(
        item = msg,
        onEditPrompt = onEditPrompt,
        onSelectBranch = onSelectBranch,
        onSpeakToggle = onSpeakToggle,
        onSpeakRestart = onSpeakRestart,
        ttsPlaybackState = ttsPlaybackState,
        ttsPlayingNodeId = ttsPlayingNodeId,
        activeTtsSpeed = activeTtsSpeed,
        onOpenSpeedModal = onOpenSpeedModal,
        onRetry = onRetry,
        onMermaidError = onMermaidError,
        onRequestModality = onRequestModality,
        onUndoMemory = onUndoMemoryForNode,
        memoryUndoTick = memoryUndoTick,
        onAdjustMaxTokens = onAdjustMaxTokensForModel,
        onDisableThinking = onDisableThinkingForModel,
        onDismissThinkingWarning = onDismissThinkingForNode,
        onSuppressThinkingWarning = onSuppressThinkingForModel,
        showMetrics = showMetrics,
        verboseTranscript = verboseTranscript,
        expandThinking = expandThinking,
        extraToolTitles = stableToolTitles.map,
        searchFocus = stableSearchFocus.focus,
        modifier = Modifier.onGloballyPositioned { coords ->
            onNodeTopPositioned(nodeId, coords.positionInParent().y.roundToInt())
        },
    )
}
