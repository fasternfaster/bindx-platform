package org.bindx.runtime.service

import android.content.Context
import android.util.Log
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.core.AiRecipe
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.AuthorizedAppDao
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.data.db.PENDING_APPROVAL_CERT_HASH
import org.bindx.runtime.data.db.RecipeWishlistDao

/**
 * Seeds the BindX Recipe Wishlist from Play Store install referrer on first launch (AST-04.3).
 * Uses local Binder IPC via [InstallReferrerClient] - requires zero `INTERNET` permission (SEC-01).
 */
object InstallReferrerSeeder {
    private const val TAG = "InstallReferrerSeeder"
    private const val PREF_CHECKED = "install_referrer_checked"
    const val EXTRA_DEBUG_REFERRER = "EXTRA_DEBUG_REFERRER"

    suspend fun seedFromReferrer(
        dao: RecipeWishlistDao,
        rawReferrer: String?,
        availableModels: List<LocalModelEntity>,
        authorizedAppDao: AuthorizedAppDao? = null,
    ): Boolean {
        val raw = rawReferrer?.trim() ?: return false
        if (raw.isEmpty()) return false
        val recipe = AiRecipe.fromReferrerQuery(raw) ?: run {
            Log.w(TAG, "Rejected invalid/unsafe install referrer payload")
            return false
        }
        val existingApproved = authorizedAppDao
            ?.getAll()
            ?.firstOrNull { app ->
                app.certHash != PENDING_APPROVAL_CERT_HASH &&
                    !app.isBlocked &&
                    app.appName.equals(recipe.callingAppName, ignoreCase = true)
            }
        val packageKey = existingApproved?.packageName ?: "referrer:${recipe.callingAppName}"
        if (existingApproved == null) {
            authorizedAppDao?.insertOrUpdate(
                AuthorizedApp(
                    packageName = packageKey,
                    certHash = PENDING_APPROVAL_CERT_HASH,
                    appName = recipe.callingAppName,
                    allowedModalities = recipe.groups.map { it.requiredModality }.distinct().joinToString(","),
                    isBlocked = true,
                ),
            )
        }
        RecipeWishlistManager.registerRecipe(
            dao = dao,
            packageName = packageKey,
            recipe = recipe,
            availableModels = availableModels,
        )
        return true
    }

    fun seedFromDebugReferrer(app: BindXApplication, rawReferrer: String?) {
        if (rawReferrer.isNullOrBlank()) return
        app.appScope.launch(Dispatchers.IO) {
            val models = app.syncIndexedModels()
            seedFromReferrer(
                dao = app.database.recipeWishlistDao(),
                rawReferrer = rawReferrer,
                availableModels = models,
                authorizedAppDao = app.database.authorizedAppDao(),
            )
        }
    }

    fun fetchAndSeedOnce(context: Context, app: BindXApplication) {
        val prefs = context.getSharedPreferences("bindx_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_CHECKED, false)) return
        prefs.edit().putBoolean(PREF_CHECKED, true).apply()

        try {
            val client = InstallReferrerClient.newBuilder(context.applicationContext).build()
            client.startConnection(
                object : InstallReferrerStateListener {
                    override fun onInstallReferrerSetupFinished(responseCode: Int) {
                        if (responseCode == InstallReferrerClient.InstallReferrerResponse.OK) {
                            val referrer = runCatching { client.installReferrer?.installReferrer }.getOrNull()
                            if (!referrer.isNullOrBlank()) {
                                app.appScope.launch(Dispatchers.IO) {
                                    val models = app.syncIndexedModels()
                                    seedFromReferrer(
                                        dao = app.database.recipeWishlistDao(),
                                        rawReferrer = referrer,
                                        availableModels = models,
                                        authorizedAppDao = app.database.authorizedAppDao(),
                                    )
                                }
                            }
                        }
                        runCatching { client.endConnection() }
                    }

                    override fun onInstallReferrerServiceDisconnected() = Unit
                },
            )
        } catch (e: Exception) {
            Log.d(TAG, "InstallReferrerClient unavailable: ${e.message}")
        }
    }
}
