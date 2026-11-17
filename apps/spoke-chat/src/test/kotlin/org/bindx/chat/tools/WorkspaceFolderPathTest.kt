package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceFolderPathTest {
    @Test
    fun primaryTreeShowsTheFolderUnderInternalStorage() {
        assertEquals(
            "Documents/Notes",
            SafWorkspace.folderPath(
                "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FNotes",
            ),
        )
    }

    @Test
    fun theInternalStorageRootIsBlank() {
        assertEquals(
            "",
            SafWorkspace.folderPath(
                "content://com.android.externalstorage.documents/tree/primary%3A",
            ),
        )
    }

    @Test
    fun aSpaceInTheFolderNameStays() {
        assertEquals(
            "My Folder",
            SafWorkspace.folderPath(
                "content://com.android.externalstorage.documents/tree/primary%3AMy%20Folder",
            ),
        )
    }

    @Test
    fun theTreeIdStopsBeforeADocumentSuffix() {
        assertEquals(
            "Download",
            SafWorkspace.folderPath(
                "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload",
            ),
        )
    }

    @Test
    fun anSdCardShowsTheFolderOnThatCard() {
        assertEquals(
            "DCIM",
            SafWorkspace.folderPath(
                "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3ADCIM",
            ),
        )
    }

    @Test
    fun aRawTreeDropsTheInternalStorageRoot() {
        assertEquals(
            "Download",
            SafWorkspace.folderPath(
                "content://com.android.externalstorage.documents/tree/raw%3A%2Fstorage%2Femulated%2F0%2FDownload",
            ),
        )
    }

    @Test
    fun blankStaysBlank() {
        assertEquals("", SafWorkspace.folderPath(""))
    }
}
