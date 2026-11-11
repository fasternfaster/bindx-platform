package org.bindx.runtime.common.folder

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/** Lets the sibling BindX app read which model folder this app already uses. It does not grant access. */
class ModelFolderProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        if (!ModelFolderShare.callerAllowed(ctx)) return null
        val cursor = MatrixCursor(arrayOf(ModelFolderShare.COLUMN_URI, ModelFolderShare.COLUMN_LABEL))
        val folder = ModelFolderShare.publishedFolder(ctx) ?: return cursor
        cursor.addRow(arrayOf(folder.uri, folder.label))
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.bindx.model_folder"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
