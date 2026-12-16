package org.bindx.manager.server

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log

/**
 * Signature-protected bridge between BindX Manager (:bindx-ui) and BindX (:bindx-service)
 * for launching ConsentActivity and querying/revoking virtual Web API client grants (SEC-08.2).
 */
object HubClientConsentBridge {
    private const val TAG = "HubClientConsentBridge"
    private const val RUNTIME_PACKAGE = "org.bindx.runtime"
    private const val CONSENT_ACTIVITY = "org.bindx.runtime.ui.ConsentActivity"
    private val PROVIDER_URI: Uri = Uri.parse("content://org.bindx.runtime.localapiclients")

    /**
     * Launches BindX's ConsentActivity for a virtual named Web API client.
     */
    fun launchConsent(context: Context, client: LocalApiClient): Boolean {
        val hubModalities = client.requestedModalities
            .flatMap { mod ->
                // Include both canonical and short names if needed so ConsentActivity displays cleanly
                listOf(LocalApiClientStore.toHubModality(mod))
            }
            .distinct()
            .joinToString(",")

        val intent = Intent().apply {
            component = ComponentName(RUNTIME_PACKAGE, CONSENT_ACTIVITY)
            putExtra("extra_package_name", client.virtualPackageName)
            putExtra("extra_cert_hash", LocalApiClientStore.WEB_API_CLIENT_CERT_HASH)
            putExtra("extra_app_name", client.appName)
            putExtra("extra_modalities", hubModalities)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch BindX ConsentActivity for ${client.appName}: ${e.message}")
            false
        }
    }

    /**
     * Queries BindX's live AuthorizedApp record for a virtual Web API client.
     * Returns null if BindX runtime is unreachable.
     */
    fun queryClientGrant(context: Context, virtualPackageName: String): HubClientGrant? {
        return try {
            val result = context.contentResolver.call(
                PROVIDER_URI,
                "query_client",
                virtualPackageName,
                null,
            ) ?: return null
            val found = result.getBoolean("found", false)
            if (!found) {
                return HubClientGrant(found = false)
            }
            val mods = result.getString("allowedModalities", "")
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            HubClientGrant(
                found = true,
                allowedModalities = mods,
                isBlocked = result.getBoolean("isBlocked", false),
                isExpired = result.getBoolean("isExpired", false),
                allowWebApi = result.getBoolean("allowWebApi", true),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query BindX grant for $virtualPackageName: ${e.message}")
            null
        }
    }

    /**
     * Revokes a virtual Web API client in BindX's Connected Apps database.
     */
    fun revokeClientInHub(context: Context, virtualPackageName: String) {
        try {
            context.contentResolver.call(
                PROVIDER_URI,
                "revoke_client",
                virtualPackageName,
                null,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to revoke $virtualPackageName in BindX: ${e.message}")
        }
    }
}
