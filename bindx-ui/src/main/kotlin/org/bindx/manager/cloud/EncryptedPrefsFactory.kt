package org.bindx.manager.cloud

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.KeyStore

/**
 * Opens [EncryptedSharedPreferences] with automatic recovery when Android Auto Backup
 * restores encrypted preference XML onto a device/reinstall without the matching
 * AndroidKeyStore master key (which otherwise throws `AEADBadTagException` on launch).
 */
internal object EncryptedPrefsFactory {
    private const val TAG = "EncryptedPrefsFactory"

    fun createOrRecover(
        context: Context,
        fileName: String,
        createFn: (Context, String) -> SharedPreferences = ::defaultCreate,
        deletePrefsFn: (Context, String) -> Unit = { ctx, name -> ctx.deleteSharedPreferences(name) },
        deleteMasterKeyFn: () -> Unit = ::defaultDeleteMasterKey,
    ): SharedPreferences {
        return try {
            createFn(context, fileName)
        } catch (firstError: Exception) {
            runCatching {
                Log.w(TAG, "EncryptedSharedPreferences '$fileName' unreadable; clearing prefs and retrying", firstError)
            }
            runCatching { deletePrefsFn(context, fileName) }
            try {
                createFn(context, fileName)
            } catch (secondError: Exception) {
                runCatching {
                    Log.w(TAG, "EncryptedSharedPreferences '$fileName' still unreadable; resetting MasterKey", secondError)
                }
                runCatching { deleteMasterKeyFn() }
                runCatching { deletePrefsFn(context, fileName) }
                createFn(context, fileName)
            }
        }
    }

    private fun defaultCreate(
        context: Context,
        fileName: String,
    ): SharedPreferences {
        val masterKey =
            MasterKey
                .Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
        return EncryptedSharedPreferences.create(
            context,
            fileName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun defaultDeleteMasterKey() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        if (keyStore.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
            keyStore.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
        }
    }
}
