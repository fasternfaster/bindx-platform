package org.bindx.runtime.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import java.security.MessageDigest
import org.bindx.core.BindXError
import org.bindx.runtime.data.db.AppDatabase
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.WEB_API_CLIENT_CERT_HASH
import org.bindx.runtime.data.db.WEB_API_CLIENT_PACKAGE_PREFIX

class AppAuthenticator(
    private val context: Context,
    private val db: AppDatabase,
) {
    companion object {
        const val APPROVED_REFERRER_CERT_HASH = "APPROVED_REFERRER"
        private const val MANAGER_PACKAGE = "org.bindx.manager"
    }

    /**
     * Authenticates a virtual named Web API client (SEC-08.2) brokered by signature-verified
     * BindX Manager (org.bindx.manager). Enforces revocation, expiration, quota, and modality grants.
     */
    suspend fun authenticateVirtualWebApiClient(
        callingUid: Int,
        virtualPackageName: String,
        requiredModality: String? = null,
    ): AuthResult {
        val pm = context.packageManager
        val packages = pm.getPackagesForUid(callingUid)
            ?: return AuthResult.Denied("Unknown caller UID: $callingUid", BindXError.ERROR_UNAUTHORIZED)
        if (MANAGER_PACKAGE !in packages) {
            return AuthResult.Denied("Only BindX Manager may broker virtual Web API clients", BindXError.ERROR_FORBIDDEN)
        }
        val sigMatch = pm.checkSignatures(context.packageName, MANAGER_PACKAGE) == PackageManager.SIGNATURE_MATCH
        if (!sigMatch) {
            return AuthResult.Denied("Signature mismatch for BindX Manager", BindXError.ERROR_FORBIDDEN)
        }
        if (!virtualPackageName.startsWith(WEB_API_CLIENT_PACKAGE_PREFIX)) {
            return AuthResult.Denied("Invalid virtual Web API client id", BindXError.ERROR_FORBIDDEN)
        }

        val app = db.authorizedAppDao().getApp(virtualPackageName, WEB_API_CLIENT_CERT_HASH)
            ?: return AuthResult.Denied("Web API client not authorized in BindX", BindXError.ERROR_UNAUTHORIZED)

        return when {
            app.isBlocked -> AuthResult.Denied("Web API client revoked by user", BindXError.ERROR_FORBIDDEN)
            app.isExpired() -> AuthResult.Denied("Web API client authorization expired", BindXError.ERROR_UNAUTHORIZED)
            app.isThrottled() -> AuthResult.Denied("Daily token quota exceeded", BindXError.ERROR_QUOTA_EXCEEDED)
            requiredModality != null && !app.allowsModality(requiredModality) -> {
                AuthResult.Denied("Modality $requiredModality not granted for ${app.appName}", BindXError.ERROR_FORBIDDEN)
            }
            else -> AuthResult.Approved(app)
        }
    }

    sealed class AuthResult {
        data class Approved(
            val app: AuthorizedApp,
        ) : AuthResult()

        data class Denied(
            val reason: String,
            val errorCode: Int,
        ) : AuthResult()

        data class RequiresConsent(
            val packageName: String,
            val certHash: String,
            val appName: String,
        ) : AuthResult()
    }

    suspend fun authenticateCaller(
        callingUid: Int = Binder.getCallingUid(),
        requiredModality: String? = null,
    ): AuthResult {
        val packageManager = context.packageManager
        val packages =
            packageManager.getPackagesForUid(callingUid)
                ?: return AuthResult.Denied("Unknown caller UID: $callingUid", BindXError.ERROR_UNAUTHORIZED)

        val packageName = packages.first()
        val certHash = getCertSha256(packageManager, packageName)
        val appName =
            try {
                val appInfo =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        packageManager.getApplicationInfo(packageName, 0)
                    }
                packageManager.getApplicationLabel(appInfo).toString()
            } catch (e: Exception) {
                packageName
            }

        val registeredApp = db.authorizedAppDao().getApp(packageName, certHash)
        val effectiveApp =
            if (registeredApp != null) {
                registeredApp
            } else {
                val referrerApp =
                    db.authorizedAppDao().getAll().firstOrNull {
                        it.certHash == APPROVED_REFERRER_CERT_HASH &&
                            !it.isBlocked &&
                            (it.packageName == "referrer:$appName" || it.appName.equals(appName, ignoreCase = true))
                    }
                if (referrerApp != null) {
                    val promoted =
                        referrerApp.copy(
                            packageName = packageName,
                            certHash = certHash,
                            appName = appName,
                            isBlocked = false,
                        )
                    db.authorizedAppDao().revokeApp(referrerApp.packageName)
                    db.authorizedAppDao().insertOrUpdate(promoted)
                    org.bindx.runtime.service.RecipeWishlistManager.reassignPackageCleanly(
                        db.recipeWishlistDao(),
                        referrerApp.packageName,
                        packageName,
                    )
                    promoted
                } else {
                    null
                }
            }

        return when {
            effectiveApp == null -> AuthResult.RequiresConsent(packageName, certHash, appName)

            effectiveApp.isBlocked -> AuthResult.Denied("Access revoked by user", BindXError.ERROR_FORBIDDEN)

            effectiveApp.isExpired() -> AuthResult.RequiresConsent(packageName, certHash, appName)

            effectiveApp.isThrottled() -> AuthResult.Denied("Daily token quota exceeded", BindXError.ERROR_QUOTA_EXCEEDED)

            requiredModality != null &&
                !effectiveApp.allowsModality(
                    requiredModality,
                )
            -> AuthResult.RequiresConsent(packageName, certHash, appName)

            else -> AuthResult.Approved(effectiveApp)
        }
    }

    fun getCertSha256(
        pm: PackageManager,
        packageName: String,
    ): String {
        return try {
            val cert =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val signingInfo = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                    if (signingInfo != null) {
                        if (signingInfo.hasMultipleSigners()) {
                            signingInfo.apkContentsSigners.first()
                        } else {
                            signingInfo.signingCertificateHistory.first()
                        }
                    } else {
                        null
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val pkgInfo = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                    pkgInfo.signatures?.firstOrNull()
                }

            if (cert == null) return "unknown_cert"

            MessageDigest
                .getInstance("SHA-256")
                .digest(cert.toByteArray())
                .joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            "error_${e.message}"
        }
    }
}
