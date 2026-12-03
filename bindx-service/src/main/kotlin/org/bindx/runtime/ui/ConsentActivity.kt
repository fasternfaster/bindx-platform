package org.bindx.runtime.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.client.BindXClient
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.RecipeWishlistEntity
import org.bindx.runtime.data.db.WishlistStatus
import org.bindx.runtime.privacy.ConsentPrefs
import org.bindx.runtime.service.ConsentNotificationManager
import org.bindx.runtime.service.ModelAssignmentResolver
import org.bindx.runtime.service.RecipeWishlistManager
import org.bindx.runtime.ui.components.ModalityChip

class ConsentActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val EXTRA_CERT_HASH = "extra_cert_hash"
        const val EXTRA_APP_NAME = "extra_app_name"
        const val EXTRA_MODALITY = "extra_modality"

        /** Comma-separated list of all modalities in this consent batch. */
        const val EXTRA_MODALITIES = "extra_modalities"
    }

    private val consentManager by lazy { ConsentNotificationManager(applicationContext) }
    private var pendingPostGrantAction: (() -> Unit)? = null
    private val resumeTick = mutableIntStateOf(0)
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        pendingPostGrantAction?.invoke()
        pendingPostGrantAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        renderFromIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderFromIntent(intent)
    }

    private fun renderFromIntent(intent: Intent) {
        val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME) ?: "Unknown Package"
        val certHash = intent.getStringExtra(EXTRA_CERT_HASH) ?: "unknown_cert"
        val appName = intent.getStringExtra(EXTRA_APP_NAME) ?: packageName
        val fromExtra = parseModalities(intent)
        val fromPending = consentManager.getPendingModalities(packageName)
        val initialModalities = (fromExtra + fromPending).distinct().ifEmpty { listOf("TEXT_LLM") }
        val defaultDuration = ConsentPrefs.defaultDurationHours(applicationContext)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xB3000000),
                ) {
                    var modalities by remember(packageName, initialModalities) {
                        mutableStateOf(initialModalities)
                    }
                    var modalityStatus by remember { mutableStateOf<Map<String, ModalityInventoryStatus>>(emptyMap()) }

                    LaunchedEffect(packageName, certHash, initialModalities, resumeTick.intValue) {
                        val alreadyApproved = withContext(Dispatchers.IO) {
                            val existing = BindXApplication.instance.database.authorizedAppDao()
                                .getApp(packageName, certHash)
                            existing != null &&
                                !existing.isBlocked &&
                                !existing.isExpired() &&
                                initialModalities.all { existing.allowsModality(it) }
                        }
                        if (alreadyApproved) {
                            consentManager.dismissConsentNotification(packageName)
                            finish()
                        }
                    }

                    LaunchedEffect(modalities) {
                        modalityStatus = withContext(Dispatchers.IO) {
                            resolveModalityInventory(modalities)
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        ConsentDialogCard(
                            appName = appName,
                            packageName = packageName,
                            modalities = modalities,
                            modalityStatus = modalityStatus,
                            defaultDurationHours = defaultDuration,
                            onApprove = { selectedModalities, durationHours, openModelsAfter ->
                                persistGrant(
                                    packageName = packageName,
                                    certHash = certHash,
                                    appName = appName,
                                    modalities = selectedModalities,
                                    durationHours = durationHours,
                                    openModelsAfter = openModelsAfter,
                                    missingModalities = selectedModalities.filter {
                                        modalityStatus[it]?.ready == false
                                    },
                                )
                            },
                            onDeny = {
                                consentManager.dismissConsentNotification(packageName)
                                finish()
                            },
                        )
                    }
                }
            }
        }
    }

    private fun parseModalities(intent: Intent): List<String> = intent.getStringExtra(EXTRA_MODALITIES)
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.distinct()
        .orEmpty()

    private suspend fun resolveModalityInventory(
        modalities: List<String>,
    ): Map<String, ModalityInventoryStatus> {
        val db = BindXApplication.instance.database
        val isUsableModel: (org.bindx.runtime.data.db.LocalModelEntity) -> Boolean = { m ->
            Modality.isUsable(m.modality) ||
                ModalityTags.of(m.modality, m.modalitiesCsv).any { tag -> Modality.isUsable(tag) }
        }
        val all = try {
            // Prefer freshly synced catalog when possible.
            BindXApplication.instance.syncIndexedModels()
                .filter { it.isAvailable && isUsableModel(it) }
        } catch (_: Exception) {
            db.localModelDao().getAllModels().filter(isUsableModel)
        }
        return modalities.associateWith { mod ->
            val matches = all.filter { ModelAssignmentResolver.matchesModality(it, mod) }
            val best = matches.maxByOrNull { it.sizeBytes } ?: matches.firstOrNull()
            if (best != null) {
                ModalityInventoryStatus(
                    ready = true,
                    detail = "Ready — ${best.displayName.ifBlank { best.modelId }}",
                )
            } else {
                ModalityInventoryStatus(
                    ready = false,
                    detail = "Needs download — add from Models",
                )
            }
        }
    }

    private fun persistGrant(
        packageName: String,
        certHash: String,
        appName: String,
        modalities: List<String>,
        durationHours: Int,
        openModelsAfter: Boolean,
        missingModalities: List<String>,
    ) {
        val expiresAt = when {
            durationHours == 0 -> System.currentTimeMillis() + (15 * 60 * 1000L)
            durationHours > 0 -> System.currentTimeMillis() + (durationHours * 60 * 60 * 1000L)
            else -> 0L
        }

        CoroutineScope(Dispatchers.IO).launch {
            val existing = BindXApplication.instance.database.authorizedAppDao()
                .getApp(packageName, certHash)
            val mergedModalities = (
                (
                    existing?.allowedModalities?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                        ?: emptyList()
                    ) + modalities
                ).distinct().joinToString(",")

            BindXApplication.instance.database.authorizedAppDao().insertOrUpdate(
                AuthorizedApp(
                    packageName = packageName,
                    certHash = certHash,
                    appName = appName,
                    allowedModalities = mergedModalities,
                    expiresAt = expiresAt,
                ),
            )
            consentManager.dismissConsentNotification(packageName)

            val fulfillPayload = if (openModelsAfter) {
                val wishlistDao = BindXApplication.instance.database.recipeWishlistDao()
                val existingWishlist = wishlistDao.getAll()
                    .filter { it.packageName == packageName && it.status != WishlistStatus.MET }
                val existingMods = existingWishlist.map { it.requiredModality.trim().uppercase() }.toSet()
                val now = System.currentTimeMillis()
                val newlyCreated = missingModalities
                    .filter { it.trim().uppercase() !in existingMods }
                    .map { mod ->
                        RecipeWishlistEntity(
                            packageName = packageName,
                            callingAppName = appName,
                            groupId = "consent_${mod.lowercase()}",
                            requiredModality = mod,
                            minTier = "SMALL",
                            purpose = "Requested by $appName",
                            status = WishlistStatus.UNMET,
                            createdAtMs = now,
                            updatedAtMs = now,
                        )
                    }
                if (newlyCreated.isNotEmpty()) {
                    wishlistDao.upsertAll(newlyCreated)
                }
                val itemsToFulfill = existingWishlist + newlyCreated
                if (itemsToFulfill.isNotEmpty()) {
                    RecipeWishlistManager.buildManagerFulfillPayload(itemsToFulfill)
                } else {
                    null
                }
            } else {
                null
            }

            withContext(Dispatchers.Main) {
                val completeGrant: () -> Unit = {
                    if (openModelsAfter) {
                        val targetMod = missingModalities.firstOrNull() ?: modalities.firstOrNull()
                        val managerLaunch = runCatching {
                            packageManager.getLaunchIntentForPackage(BindXClient.BINDX_MANAGER_PACKAGE)
                        }.getOrNull()
                        if (managerLaunch != null && fulfillPayload != null) {
                            val fulfillIntent = Intent(BindXClient.ACTION_FULFILL_RECIPE).apply {
                                setPackage(BindXClient.BINDX_MANAGER_PACKAGE)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                putExtra(BindXClient.EXTRA_WISHLIST_PAYLOAD, fulfillPayload)
                                putExtra(BindXClient.EXTRA_CALLING_APP_NAME, appName)
                                if (targetMod != null) putExtra("EXTRA_MODALITY", targetMod)
                            }
                            runCatching { startActivity(fulfillIntent) }
                                .onFailure {
                                    managerLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { startActivity(managerLaunch) }
                                }
                        } else if (managerLaunch != null) {
                            managerLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { startActivity(managerLaunch) }
                        } else {
                            val hubIntent = Intent(this@ConsentActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                if (targetMod != null) putExtra("EXTRA_MODALITY", targetMod)
                            }
                            startActivity(hubIntent)
                        }
                    }
                    finish()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        this@ConsentActivity,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED &&
                    !isFinishing &&
                    !isDestroyed
                ) {
                    pendingPostGrantAction = completeGrant
                    getSharedPreferences("bindx_prefs", MODE_PRIVATE)
                        .edit()
                        .putBoolean("notif_rationale_shown", true)
                        .putBoolean("notif_permission_requested", true)
                        .apply()
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    completeGrant()
                }
            }
        }
    }
}

data class ModalityInventoryStatus(
    val ready: Boolean,
    val detail: String,
)

@Composable
fun ConsentDialogCard(
    appName: String,
    packageName: String,
    modalities: List<String>,
    modalityStatus: Map<String, ModalityInventoryStatus>,
    defaultDurationHours: Int = ConsentPrefs.DEFAULT_DURATION_HOURS,
    onApprove: (selectedModalities: List<String>, durationHours: Int, openModelsAfter: Boolean) -> Unit,
    onDeny: () -> Unit,
) {
    var selectedDuration by remember(defaultDurationHours) { mutableIntStateOf(defaultDurationHours) }
    var selectedModalities by remember(modalities) { mutableStateOf(modalities.toSet()) }
    var isSubmitting by remember(packageName, modalities) { mutableStateOf(false) }
    val orderedSelectedModalities = remember(modalities, selectedModalities) {
        modalities.filter { it in selectedModalities }
    }
    val anyMissing = orderedSelectedModalities.any { modalityStatus[it]?.ready == false }
    val scroll = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    val screenH = LocalConfiguration.current.screenHeightDp
    val maxCardHeight = (screenH * 0.88f).dp
    val scrollCueTransition = rememberInfiniteTransition(label = "consentScrollPulse")
    val scrollCueAlpha by scrollCueTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "consentScrollPulseAlpha",
    )

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        border = BorderStroke(1.dp, Color(0xFF333333)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxCardHeight)
            .wrapContentHeight(),
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth(),
        ) {
            // --- Header (always visible) ---
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF2A2A2A),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            AppIconImage(
                                packageName = packageName,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = "Connects to",
                        tint = Color(0xFF4FC3F7),
                        modifier = Modifier.size(24.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF2A2A2A),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            AppIconImage(
                                packageName = BindXClient.BINDX_RUNTIME_PACKAGE,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = appName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "wants access to BindX on-device AI",
                    fontSize = 12.sp,
                    color = Color(0xFF9E9E9E),
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = packageName,
                    fontSize = 10.sp,
                    color = Color(0xFF666666),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = Color(0xFF333333))

            // --- Scrollable middle container ---
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScrollWithIndicator(scroll)
                        .padding(top = 10.dp, bottom = 10.dp, end = 8.dp),
                ) {
                    Text(
                        text = "Requested capabilities",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFCCCCCC),
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    modalities.forEach { modality ->
                        val isChecked = modality in selectedModalities
                        val toggle = {
                            selectedModalities = if (isChecked) {
                                selectedModalities - modality
                            } else {
                                selectedModalities + modality
                            }
                        }
                        val status = modalityStatus[modality]
                        val ready = status?.ready == true
                        val detail = status?.detail
                            ?: if (status == null) "Checking models…" else "Needs download — add from Models"

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isChecked) Color(0xFF262626) else Color(0xFF1F1F1F),
                            border = BorderStroke(
                                1.dp,
                                when {
                                    !isChecked -> Color(0xFF333333)
                                    ready -> Color(0xFF00E676).copy(alpha = 0.35f)
                                    else -> Color(0xFFFFB74D).copy(alpha = 0.35f)
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { toggle() },
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(10.dp)
                                    .fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { toggle() },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = Color(0xFF00E676),
                                        uncheckedColor = Color(0xFF78909C),
                                        checkmarkColor = Color.Black,
                                    ),
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    ModalityChip(modality = modality)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = detail,
                                        fontSize = 12.sp,
                                        color = if (ready) Color(0xFFA5D6A7) else Color(0xFFFFE0B2),
                                    )
                                }
                                if (status != null) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (ready) Color(0xFF1B382B) else Color(0xFF2E2416),
                                        border = BorderStroke(
                                            1.dp,
                                            if (ready) {
                                                Color(0xFF00E676).copy(alpha = 0.45f)
                                            } else {
                                                Color(0xFFFFB74D).copy(alpha = 0.45f)
                                            },
                                        ),
                                    ) {
                                        Text(
                                            text = if (ready) "Installed" else "Missing",
                                            color = if (ready) Color(0xFFA5D6A7) else Color(0xFFFFE0B2),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = "Grant Access Duration:",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFCCCCCC),
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    // Order: Always, 24h, 7d, Session (matches ConsentPrefs.OPTIONS)
                    val options = ConsentPrefs.OPTIONS.map { hours ->
                        Triple(hours, ConsentPrefs.labelFor(hours), ConsentPrefs.descriptionFor(hours))
                    }

                    options.forEach { (duration, title, desc) ->
                        val isSelected = selectedDuration == duration
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) Color(0xFF1B382B) else Color(0xFF252525),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) Color(0xFF00E676) else Color(0xFF333333),
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { selectedDuration = duration },
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = if (isSelected) Color(0xFF00E676) else Color(0xFF666666),
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = title,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        color = if (isSelected) Color.White else Color(0xFFCCCCCC),
                                    )
                                    Text(
                                        text = desc,
                                        fontSize = 11.sp,
                                        color = if (isSelected) Color(0xFFA5D6A7) else Color(0xFF888888),
                                    )
                                }
                            }
                        }
                    }

                    if (scroll.canScrollForward) {
                        Spacer(modifier = Modifier.height(36.dp))
                    }
                }

                if (scroll.canScrollForward) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xEE101720),
                        border = BorderStroke(1.dp, Color(0xFF4FC3F7).copy(alpha = scrollCueAlpha * 0.7f)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 6.dp)
                            .clickable {
                                coroutineScope.launch {
                                    scroll.animateScrollTo(scroll.maxValue)
                                }
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Scroll down",
                                tint = Color(0xFF4FC3F7).copy(alpha = scrollCueAlpha),
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Scroll down for more",
                                color = Color(0xFF4FC3F7).copy(alpha = scrollCueAlpha),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // --- Pinned bottom action bar ---
            HorizontalDivider(color = Color(0xFF333333))
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDeny,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFFF5252),
                    ),
                    border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Deny", fontWeight = FontWeight.Bold)
                }

                val approveText = if (orderedSelectedModalities.size == modalities.size) {
                    "Approve"
                } else {
                    "Approve (${orderedSelectedModalities.size}/${modalities.size})"
                }
                Button(
                    onClick = {
                        if (!isSubmitting) {
                            isSubmitting = true
                            onApprove(orderedSelectedModalities, selectedDuration, false)
                        }
                    },
                    enabled = orderedSelectedModalities.isNotEmpty() && !isSubmitting,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF00E676),
                        contentColor = Color.Black,
                    ),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(approveText, fontWeight = FontWeight.Bold)
                }
            }

            if (anyMissing) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        if (!isSubmitting) {
                            isSubmitting = true
                            onApprove(orderedSelectedModalities, selectedDuration, true)
                        }
                    },
                    enabled = orderedSelectedModalities.isNotEmpty() && !isSubmitting,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFFFB74D),
                    ),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D).copy(alpha = 0.55f)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Approve & add missing models", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}
