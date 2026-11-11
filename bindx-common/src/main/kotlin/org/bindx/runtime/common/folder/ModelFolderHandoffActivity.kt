package org.bindx.runtime.common.folder

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * Returns this app's model-folder tree to the sibling that asked, with a persistable grant.
 * The sibling shows its own approval first. This screen does not draw.
 */
class ModelFolderHandoffActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = callingPackage
        val folder = ModelFolderShare.publishedFolder(this)
        if (caller == null || !ModelFolderShare.packageAllowed(this, caller) || folder == null ||
            !folder.uri.startsWith("content://", ignoreCase = true)
        ) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val uri = Uri.parse(folder.uri)
        val result = Intent().apply {
            data = uri
            clipData = ClipData.newRawUri("model-folder", uri)
            addFlags(ModelFolderShare.GRANT_FLAGS)
        }
        setResult(RESULT_OK, result)
        finish()
    }
}
