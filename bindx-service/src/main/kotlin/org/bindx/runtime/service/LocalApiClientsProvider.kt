package org.bindx.runtime.service

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.WEB_API_CLIENT_CERT_HASH
import org.json.JSONArray
import org.json.JSONObject

/**
 * Signature-protected ContentProvider (org.bindx.manager.permission.BIND_CLOUD) allowing
 * BindX Manager (:bindx-ui) to query and revoke virtual named Web API clients in BindX's
 * AuthorizedApp table without exposing any network permission to :bindx-service (SEC-08.2).
 */
class LocalApiClientsProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val db = BindXApplication.instance.database
        return when (method) {
            METHOD_QUERY_CLIENT -> {
                val pkg = arg?.trim().orEmpty()
                val app = if (pkg.isNotEmpty()) {
                    runBlocking { db.authorizedAppDao().getApp(pkg, WEB_API_CLIENT_CERT_HASH) }
                } else {
                    null
                }
                Bundle().apply {
                    putBoolean(KEY_FOUND, app != null)
                    if (app != null) {
                        putString(KEY_PACKAGE_NAME, app.packageName)
                        putString(KEY_APP_NAME, app.appName)
                        putString(KEY_ALLOWED_MODALITIES, app.allowedModalities)
                        putBoolean(KEY_IS_BLOCKED, app.isBlocked)
                        putBoolean(KEY_IS_EXPIRED, app.isExpired())
                        putLong(KEY_EXPIRES_AT, app.expiresAt)
                        putBoolean(KEY_ALLOW_WEB_API, app.allowWebApi)
                    }
                }
            }

            METHOD_REVOKE_CLIENT -> {
                val pkg = arg?.trim().orEmpty()
                if (pkg.isNotEmpty()) {
                    runBlocking { db.authorizedAppDao().revokeApp(pkg) }
                }
                Bundle().apply { putBoolean(KEY_OK, true) }
            }

            METHOD_LIST_CLIENTS -> {
                val clients = runBlocking {
                    db.authorizedAppDao().getAll().filter { it.isWebApiClient() }
                }
                val arr = JSONArray()
                for (c in clients) {
                    arr.put(
                        JSONObject().apply {
                            put("packageName", c.packageName)
                            put("appName", c.appName)
                            put("allowedModalities", c.allowedModalities)
                            put("isBlocked", c.isBlocked)
                            put("isExpired", c.isExpired())
                            put("expiresAt", c.expiresAt)
                            put("allowWebApi", c.allowWebApi)
                        },
                    )
                }
                Bundle().apply { putString(KEY_CLIENTS_JSON, arr.toString()) }
            }

            else -> Bundle()
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "org.bindx.runtime.localapiclients"
        const val METHOD_QUERY_CLIENT = "query_client"
        const val METHOD_REVOKE_CLIENT = "revoke_client"
        const val METHOD_LIST_CLIENTS = "list_clients"

        const val KEY_FOUND = "found"
        const val KEY_OK = "ok"
        const val KEY_PACKAGE_NAME = "packageName"
        const val KEY_APP_NAME = "appName"
        const val KEY_ALLOWED_MODALITIES = "allowedModalities"
        const val KEY_IS_BLOCKED = "isBlocked"
        const val KEY_IS_EXPIRED = "isExpired"
        const val KEY_EXPIRES_AT = "expiresAt"
        const val KEY_ALLOW_WEB_API = "allowWebApi"
        const val KEY_CLIENTS_JSON = "clientsJson"
    }
}
