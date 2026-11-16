package org.bindx.runtime.common.folder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFolderShareTest {
    private val contentJoe = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models"
    private val fileJoe = "file:///storage/emulated/0/Documents/LLM%20Models"
    private val contentOther = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2Fmodels"

    @Test
    fun aContentTreeAndTheSameFilePathAreOneFolder() {
        assertTrue(ModelFolderShare.sameFolder(contentJoe, fileJoe))
        val decodedContentJoe = "content://com.android.externalstorage.documents/tree/primary:Documents/LLM Models"
        assertTrue(ModelFolderShare.sameFolder(decodedContentJoe, fileJoe))
        assertTrue(ModelFolderShare.sameFolder(decodedContentJoe, contentJoe))
        assertEquals("documents/llm models", ModelFolderShare.folderKey(contentJoe))
        assertEquals("documents/llm models", ModelFolderShare.folderKey(decodedContentJoe))
        assertEquals("Internal storage/Documents/LLM Models", ModelFolderShare.folderLabel(contentJoe))
        assertEquals("Internal storage/Documents/LLM Models", ModelFolderShare.folderLabel(decodedContentJoe))
    }

    @Test
    fun anEmptyAppAdoptsTheSiblingContentTree() {
        val offer = ModelFolderShare.offer(emptyList(), RemoteFolder(contentJoe, ""), addAlongside = false)
        assertTrue(offer is FolderOffer.Adopt)
        assertEquals("Internal storage/Documents/LLM Models", offer!!.label)
        assertFalse(offer.adding)
    }

    @Test
    fun aFilePathForTheSamePlaceStillTakesTheContentGrant() {
        val offer = ModelFolderShare.offer(listOf(fileJoe), RemoteFolder(contentJoe, "Models"), addAlongside = true)
        assertTrue(offer is FolderOffer.Adopt)
        assertFalse(offer!!.adding)
    }

    @Test
    fun aHeldContentTreeIsNotOfferedAgain() {
        assertNull(ModelFolderShare.offer(listOf(contentJoe), RemoteFolder(fileJoe, "Models"), addAlongside = true))
        assertNull(ModelFolderShare.offer(listOf(contentJoe), RemoteFolder(contentJoe, "Models"), addAlongside = false))
    }

    @Test
    fun bindxAddsAManagerFolderAndTheManagerKeepsItsOwn() {
        val remote = RemoteFolder(contentJoe, "Models")
        val added = ModelFolderShare.offer(listOf(contentOther), remote, addAlongside = true)
        assertTrue(added is FolderOffer.Adopt)
        assertTrue(added!!.adding)
        assertNull(ModelFolderShare.offer(listOf(contentOther), remote, addAlongside = false))
    }

    @Test
    fun aFileFolderOpensThePickerOnThatLocation() {
        val offer = ModelFolderShare.offer(emptyList(), RemoteFolder(fileJoe, ""), addAlongside = false)
        assertTrue(offer is FolderOffer.Pick)
        val expectedDocUri = "content://com.android.externalstorage.documents/document/primary%3ADocuments%2FLLM%20Models"
        assertEquals(expectedDocUri, ModelFolderShare.pickerInitialUri(fileJoe))
        assertEquals(expectedDocUri, ModelFolderShare.pickerInitialUri(contentJoe))
    }

    @Test
    fun aDismissedFolderIsNotOfferedAgain() {
        val remote = RemoteFolder(contentJoe, "Models")
        assertNull(
            ModelFolderShare.offer(
                emptyList(),
                remote,
                addAlongside = true,
                dismissedUri = fileJoe,
            ),
        )
    }
}
