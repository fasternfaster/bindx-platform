package org.bindx.runtime.common.folder

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import org.bindx.runtime.common.UriUtils

/**
 * The model folder chosen in BindX or Model Manager.
 * A tree URI permission belongs to the app that received it, so the other app
 * must be handed that permission or pick the folder itself.
 */
data class RemoteFolder(
    val uri: String,
    val label: String,
)

/** What this app should offer when the sibling already has a model folder. */
sealed class FolderOffer {
    abstract val uri: String
    abstract val label: String

    /** True when this app already has other folders. Those folders stay. */
    abstract val adding: Boolean

    /** Sibling holds a content tree. Ask, then accept its persistable grant. */
    data class Adopt(
        override val uri: String,
        override val label: String,
        override val adding: Boolean,
    ) : FolderOffer()

    /** Sibling folder is a file path, which cannot be granted. Ask, then open the system picker there. */
    data class Pick(
        override val uri: String,
        override val label: String,
        override val adding: Boolean,
    ) : FolderOffer()
}

object ModelFolderShare {
    const val PERMISSION = "org.bindx.permission.READ_MODEL_FOLDER"
    const val RUNTIME_PACKAGE = "org.bindx.runtime"
    const val MANAGER_PACKAGE = "org.bindx.manager"
    const val COLUMN_URI = "uri"
    const val COLUMN_LABEL = "label"
    const val MANAGER_PREFS = "model_manager_prefs"
    const val MANAGER_URI_KEY = "selected_tree_uri"
    const val RUNTIME_PREFS = "bindx_prefs"
    const val RUNTIME_URI_KEY = "selected_folder_uri"

    const val GRANT_FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    fun siblingPackage(packageName: String): String? = when (packageName) {
        MANAGER_PACKAGE -> RUNTIME_PACKAGE
        RUNTIME_PACKAGE -> MANAGER_PACKAGE
        else -> null
    }

    fun siblingName(packageName: String): String = when (packageName) {
        MANAGER_PACKAGE -> "BindX"
        RUNTIME_PACKAGE -> "Model Manager"
        else -> "the other BindX app"
    }

    /**
     * Offer the sibling folder when this app does not already hold it as a content tree.
     * A file path for the same place still adopts a content tree, because a file path is not a grant.
     * [addAlongside] is for BindX, which keeps its other folders. Model Manager has one folder,
     * so it adopts the sibling only when it has none.
     */
    fun offer(localUris: Collection<String>, remote: RemoteFolder?, addAlongside: Boolean): FolderOffer? {
        if (remote == null || remote.uri.isBlank()) return null
        val locals = localUris.filter { it.isNotBlank() }
        val remoteContent = remote.uri.startsWith("content://", ignoreCase = true)
        val alreadyHeld = locals.any { local ->
            sameFolder(local, remote.uri) && (local.startsWith("content://", ignoreCase = true) || !remoteContent)
        }
        if (alreadyHeld) return null
        val adding = locals.any { !sameFolder(it, remote.uri) }
        if (adding && !addAlongside) return null
        val label = remote.label.ifBlank { folderLabel(remote.uri) }
        return if (remoteContent) {
            FolderOffer.Adopt(remote.uri, label, adding)
        } else {
            FolderOffer.Pick(remote.uri, label, adding)
        }
    }

    fun sameFolder(a: String, b: String): Boolean {
        val left = folderKey(a)
        val right = folderKey(b)
        return left.isNotBlank() && left == right
    }

    fun folderLabel(uri: String): String {
        val decoded = decodeFolder(uri)
        val relative = when {
            decoded.startsWith("content://") -> {
                val doc = treeDocumentId(uri)
                if (doc.contains(":")) doc.substringAfter(":") else doc.substringAfterLast("/")
            }

            decoded.startsWith("file://") -> decoded.removePrefix("file://")

            else -> decoded
        }
        val clean = relative
            .removePrefix("/storage/emulated/0/")
            .removePrefix("/sdcard/")
            .trim('/')
        return if (clean.isBlank()) "Internal storage" else "Internal storage/$clean"
    }

    /** Document URI passed to the system folder picker. A tree the caller cannot access is ignored by the picker. */
    fun pickerInitialUri(folderUri: String): String {
        if (folderUri.startsWith("content://", ignoreCase = true)) return folderUri
        val decoded = decodeFolder(folderUri).removePrefix("file://")
        val relative = decoded
            .removePrefix("/storage/emulated/0/")
            .removePrefix("/sdcard/")
            .trimStart('/')
        return "content://com.android.externalstorage.documents/document/${encodeComponent("primary:$relative")}"
    }

    fun publishedFolder(context: Context): RemoteFolder? {
        val uri = when (context.packageName) {
            MANAGER_PACKAGE -> context.getSharedPreferences(MANAGER_PREFS, Context.MODE_PRIVATE)
                .getString(MANAGER_URI_KEY, null)

            RUNTIME_PACKAGE -> context.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
                .getString(RUNTIME_URI_KEY, null)

            else -> null
        }?.takeIf { it.isNotBlank() } ?: return null
        return RemoteFolder(uri, folderLabel(uri))
    }

    fun readRemoteFolder(context: Context): RemoteFolder? {
        val sibling = siblingPackage(context.packageName) ?: return null
        val installed = runCatching { context.packageManager.getPackageInfo(sibling, 0) }.isSuccess
        if (!installed) return null
        val queryUri = Uri.parse("content://$sibling.modelfolder/folder")
        return runCatching {
            context.contentResolver.query(
                queryUri,
                arrayOf(COLUMN_URI, COLUMN_LABEL),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val uri = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: return@use null
                val label = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: folderLabel(uri)
                RemoteFolder(uri, label)
            }
        }.getOrNull()
    }

    fun handoffIntent(siblingPackage: String): Intent = Intent().setComponent(
        ComponentName(siblingPackage, ModelFolderHandoffActivity::class.java.name),
    )

    /** Keeps a folder permission the sibling just handed over. Write is required for downloads. */
    fun takeGrantedFolder(context: Context, uri: Uri, needWrite: Boolean): Boolean {
        val resolver = context.contentResolver
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, readWrite)
            return true
        } catch (_: SecurityException) {
            if (needWrite) return false
        }
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun packageAllowed(context: Context, packageName: String): Boolean {
        if (packageName != siblingPackage(context.packageName)) return false
        return sameSigner(context, packageName)
    }

    fun callerAllowed(context: Context): Boolean {
        val uid = android.os.Binder.getCallingUid()
        val packages = context.packageManager.getPackagesForUid(uid).orEmpty()
        return packages.any { packageAllowed(context, it) }
    }

    internal fun folderKey(uri: String): String {
        val decoded = decodeFolder(uri).trim().trimEnd('/')
        val raw = when {
            decoded.startsWith("content://") -> {
                val doc = treeDocumentId(uri)
                if (doc.contains(":")) doc.substringAfter(":") else doc.substringAfterLast("/")
            }

            decoded.startsWith("file://") -> decoded.removePrefix("file://")

            else -> decoded
        }
        return raw
            .removePrefix("/storage/emulated/0/")
            .removePrefix("/sdcard/")
            .trim('/')
            .lowercase()
    }

    private fun treeDocumentId(rawUri: String): String {
        // Take the id before decoding. A decoded id contains slashes that are part of the path.
        val encoded = rawUri.substringAfter("/document/", "")
            .ifEmpty { rawUri.substringAfter("/tree/", "") }
            .substringBefore("?")
            .substringBefore("#")
            .substringBefore("/")
        return decodeFolder(encoded)
    }

    private fun decodeFolder(raw: String): String = UriUtils.decodeUri(raw.replace("+", "%2B"))

    /** Encodes a document id the way the external-storage provider expects it. */
    private fun encodeComponent(raw: String): String = buildString {
        raw.toByteArray(Charsets.UTF_8).forEach { byte ->
            val value = byte.toInt() and 0xFF
            val ch = value.toChar()
            if (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' || ch == '~') {
                append(ch)
            } else {
                append('%')
                append("%02X".format(value))
            }
        }
    }

    private fun sameSigner(context: Context, packageName: String): Boolean {
        val mine = certificates(context, context.packageName)
        val other = certificates(context, packageName)
        if (mine.isEmpty() || other.isEmpty()) return false
        return mine.any { left -> other.any { right -> left.contentEquals(right) } }
    }

    private fun certificates(context: Context, packageName: String): List<ByteArray> {
        val manager = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signing = info.signingInfo ?: return emptyList()
            val signers = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
            signers?.map { it.toByteArray() }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            val info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures?.map { it.toByteArray() }.orEmpty()
        }
    }
}
