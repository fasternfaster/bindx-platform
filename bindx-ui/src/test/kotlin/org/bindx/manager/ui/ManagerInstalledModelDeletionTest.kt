package org.bindx.manager.ui

import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bindx.manager.ui.model.InstalledFileInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagerInstalledModelDeletionTest {

    @Test
    fun testExtractShardInfo() {
        val shard1 = ManagerModelDeleter.extractShardInfo("llama-3-8b-00001-of-00003.gguf")
        assertTrue(shard1.isShard)
        assertEquals("llama-3-8b", shard1.groupKey)

        val shard2 = ManagerModelDeleter.extractShardInfo("model-part01-of-04.bin")
        assertTrue(shard2.isShard)
        assertEquals("model", shard2.groupKey)

        val shard3 = ManagerModelDeleter.extractShardInfo("phi-2.part2.gguf")
        assertTrue(shard3.isShard)
        assertEquals("phi-2", shard3.groupKey)

        val nonShard = ManagerModelDeleter.extractShardInfo("gemma-2b.gguf")
        assertFalse(nonShard.isShard)
        assertEquals("gemma-2b", nonShard.groupKey)
    }

    @Test
    fun testDeleteDedicatedDirectoryItem_deletesDirectoryAndPreservesTreeRoot() {
        val treeUri = mockk<Uri>()
        val dirUri = mockk<Uri>()
        every { treeUri.toString() } returns "content://provider/tree/root"
        every { dirUri.toString() } returns "content://provider/tree/root/document/dedicated-pack"

        val dirDoc = mockk<DocumentFile>(relaxed = true)
        every { dirDoc.isDirectory } returns true
        every { dirDoc.uri } returns dirUri
        every { dirDoc.delete() } returns true

        val target = InstalledFileInfo(name = "dedicated-pack", sizeBytes = 1000L, documentFile = dirDoc)

        val deleted = ManagerModelDeleter.deleteInstalledModel(
            toDelete = target,
            selectedTreeUri = treeUri,
        )

        assertTrue(deleted)
        verify(exactly = 1) { dirDoc.delete() }
    }

    @Test
    fun testDeleteDedicatedDirectory_neverDeletesTreeRootDirectly() {
        val treeUri = mockk<Uri>()
        every { treeUri.toString() } returns "content://provider/tree/root"

        val dirDoc = mockk<DocumentFile>(relaxed = true)
        every { dirDoc.isDirectory } returns true
        every { dirDoc.uri } returns treeUri // Item matches tree root!

        val target = InstalledFileInfo(name = "root", sizeBytes = 0L, documentFile = dirDoc)

        val deleted = ManagerModelDeleter.deleteInstalledModel(
            toDelete = target,
            selectedTreeUri = treeUri,
        )

        assertFalse("Must never delete selected tree root", deleted)
        verify(exactly = 0) { dirDoc.delete() }
    }

    @Test
    fun testDeleteDedicatedParentFolder_whenParentIsNotTreeRootAndContainsNoOtherModels() {
        val treeUri = mockk<Uri>()
        every { treeUri.toString() } returns "content://provider/tree/root"

        val parentUri = mockk<Uri>()
        every { parentUri.toString() } returns "content://provider/tree/root/document/gemma-folder"

        val weightUri = mockk<Uri>()
        every { weightUri.toString() } returns "content://provider/tree/root/document/gemma-folder%2Fgemma.gguf"

        val parentDoc = mockk<DocumentFile>(relaxed = true)
        every { parentDoc.uri } returns parentUri
        every { parentDoc.isDirectory } returns true
        every { parentDoc.delete() } returns true

        val weightDoc = mockk<DocumentFile>(relaxed = true)
        every { weightDoc.uri } returns weightUri
        every { weightDoc.isDirectory } returns false
        every { weightDoc.parentFile } returns parentDoc

        val target = InstalledFileInfo(name = "gemma.gguf", sizeBytes = 2000L, documentFile = weightDoc)

        val deleted = ManagerModelDeleter.deleteInstalledModel(
            toDelete = target,
            selectedTreeUri = treeUri,
            installedFiles = listOf(target),
        )

        assertTrue(deleted)
        verify(exactly = 1) { parentDoc.delete() }
    }

    @Test
    fun testDeleteLooseFileInTreeRoot_deletesWeightAndCompanions_preservesTreeRootAndSiblings() {
        val treeUri = mockk<Uri>()
        every { treeUri.toString() } returns "content://provider/tree/root"

        val parentTreeDoc = mockk<DocumentFile>(relaxed = true)
        every { parentTreeDoc.uri } returns treeUri
        every { parentTreeDoc.isDirectory } returns true

        val targetWeightUri = mockk<Uri>()
        every { targetWeightUri.toString() } returns "content://provider/tree/root/document/phi-2.gguf"
        val targetDoc = mockk<DocumentFile>(relaxed = true)
        every { targetDoc.uri } returns targetWeightUri
        every { targetDoc.name } returns "phi-2.gguf"
        every { targetDoc.isDirectory } returns false
        every { targetDoc.parentFile } returns parentTreeDoc
        every { targetDoc.delete() } returns true

        val companionJsonDoc = mockk<DocumentFile>(relaxed = true)
        val jsonUri = mockk<Uri>()
        every { jsonUri.toString() } returns "content://provider/tree/root/document/phi-2.json"
        every { companionJsonDoc.uri } returns jsonUri
        every { companionJsonDoc.name } returns "phi-2.json"
        every { companionJsonDoc.isDirectory } returns false
        every { companionJsonDoc.delete() } returns true

        val companionTokDoc = mockk<DocumentFile>(relaxed = true)
        val tokUri = mockk<Uri>()
        every { tokUri.toString() } returns "content://provider/tree/root/document/phi-2.tokenizer.json"
        every { companionTokDoc.uri } returns tokUri
        every { companionTokDoc.name } returns "phi-2.tokenizer.json"
        every { companionTokDoc.isDirectory } returns false
        every { companionTokDoc.delete() } returns true

        val siblingModelDoc = mockk<DocumentFile>(relaxed = true)
        val siblingUri = mockk<Uri>()
        every { siblingUri.toString() } returns "content://provider/tree/root/document/qwen.gguf"
        every { siblingModelDoc.uri } returns siblingUri
        every { siblingModelDoc.name } returns "qwen.gguf"
        every { siblingModelDoc.isDirectory } returns false

        val siblingDirDoc = mockk<DocumentFile>(relaxed = true)
        val siblingDirUri = mockk<Uri>()
        every { siblingDirUri.toString() } returns "content://provider/tree/root/document/mistral-dir"
        every { siblingDirDoc.uri } returns siblingDirUri
        every { siblingDirDoc.name } returns "mistral-dir"
        every { siblingDirDoc.isDirectory } returns true

        every { parentTreeDoc.listFiles() } returns arrayOf(
            targetDoc,
            companionJsonDoc,
            companionTokDoc,
            siblingModelDoc,
            siblingDirDoc,
        )

        val targetItem = InstalledFileInfo("phi-2.gguf", 1000L, targetDoc)
        val siblingItem = InstalledFileInfo("qwen.gguf", 2000L, siblingModelDoc)

        val deleted = ManagerModelDeleter.deleteInstalledModel(
            toDelete = targetItem,
            selectedTreeUri = treeUri,
            installedFiles = listOf(targetItem, siblingItem),
        )

        assertTrue(deleted)
        verify(exactly = 1) { targetDoc.delete() }
        verify(exactly = 1) { companionJsonDoc.delete() }
        verify(exactly = 1) { companionTokDoc.delete() }
        verify(exactly = 0) { parentTreeDoc.delete() }
        verify(exactly = 0) { siblingModelDoc.delete() }
        verify(exactly = 0) { siblingDirDoc.delete() }
    }

    @Test
    fun testDeleteLooseShardedModel_deletesAllTargetShardsOnly() {
        val treeUri = mockk<Uri>()
        every { treeUri.toString() } returns "content://provider/tree/root"

        val parentTreeDoc = mockk<DocumentFile>(relaxed = true)
        every { parentTreeDoc.uri } returns treeUri
        every { parentTreeDoc.isDirectory } returns true

        val shard1Doc = mockk<DocumentFile>(relaxed = true)
        every { shard1Doc.name } returns "llama-3-00001-of-00002.gguf"
        every { shard1Doc.isDirectory } returns false
        every { shard1Doc.parentFile } returns parentTreeDoc
        every { shard1Doc.delete() } returns true

        val shard2Doc = mockk<DocumentFile>(relaxed = true)
        every { shard2Doc.name } returns "llama-3-00002-of-00002.gguf"
        every { shard2Doc.isDirectory } returns false
        every { shard2Doc.parentFile } returns parentTreeDoc
        every { shard2Doc.delete() } returns true

        val otherShardDoc = mockk<DocumentFile>(relaxed = true)
        every { otherShardDoc.name } returns "other-model-00001-of-00002.gguf"
        every { otherShardDoc.isDirectory } returns false

        every { parentTreeDoc.listFiles() } returns arrayOf(shard1Doc, shard2Doc, otherShardDoc)

        val targetItem = InstalledFileInfo("llama-3-00001-of-00002.gguf", 1000L, shard1Doc)
        val otherItem = InstalledFileInfo("other-model-00001-of-00002.gguf", 1000L, otherShardDoc)

        val deleted = ManagerModelDeleter.deleteInstalledModel(
            toDelete = targetItem,
            selectedTreeUri = treeUri,
            installedFiles = listOf(targetItem, otherItem),
        )

        assertTrue(deleted)
        verify(exactly = 1) { shard1Doc.delete() }
        verify(exactly = 1) { shard2Doc.delete() }
        verify(exactly = 0) { otherShardDoc.delete() }
        verify(exactly = 0) { parentTreeDoc.delete() }
    }

    @Test
    fun testSharedFolderWithMultipleInstalledModels_fallsBackToLooseDeletion() {
        val treeUri = mockk<Uri>()
        every { treeUri.toString() } returns "content://provider/tree/root"

        val sharedParentUri = mockk<Uri>()
        every { sharedParentUri.toString() } returns "content://provider/tree/root/document/shared-folder"

        val sharedParentDoc = mockk<DocumentFile>(relaxed = true)
        every { sharedParentDoc.uri } returns sharedParentUri
        every { sharedParentDoc.isDirectory } returns true

        val modelAWeightUri = mockk<Uri>()
        every { modelAWeightUri.toString() } returns "content://provider/tree/root/document/shared-folder%2FmodelA.gguf"
        val modelADoc = mockk<DocumentFile>(relaxed = true)
        every { modelADoc.uri } returns modelAWeightUri
        every { modelADoc.name } returns "modelA.gguf"
        every { modelADoc.isDirectory } returns false
        every { modelADoc.parentFile } returns sharedParentDoc
        every { modelADoc.delete() } returns true

        val modelAJsonDoc = mockk<DocumentFile>(relaxed = true)
        val aJsonUri = mockk<Uri>()
        every { aJsonUri.toString() } returns "content://provider/tree/root/document/shared-folder%2FmodelA.json"
        every { modelAJsonDoc.uri } returns aJsonUri
        every { modelAJsonDoc.name } returns "modelA.json"
        every { modelAJsonDoc.isDirectory } returns false
        every { modelAJsonDoc.delete() } returns true

        val modelBDoc = mockk<DocumentFile>(relaxed = true)
        val bUri = mockk<Uri>()
        every { bUri.toString() } returns "content://provider/tree/root/document/shared-folder%2FmodelB.gguf"
        every { modelBDoc.uri } returns bUri
        every { modelBDoc.name } returns "modelB.gguf"
        every { modelBDoc.isDirectory } returns false
        every { modelBDoc.parentFile } returns sharedParentDoc

        every { sharedParentDoc.listFiles() } returns arrayOf(modelADoc, modelAJsonDoc, modelBDoc)

        val targetItem = InstalledFileInfo("modelA.gguf", 1000L, modelADoc)
        val siblingItem = InstalledFileInfo("modelB.gguf", 2000L, modelBDoc)

        val deleted = ManagerModelDeleter.deleteInstalledModel(
            toDelete = targetItem,
            selectedTreeUri = treeUri,
            installedFiles = listOf(targetItem, siblingItem),
        )

        assertTrue(deleted)
        verify(exactly = 0) { sharedParentDoc.delete() }
        verify(exactly = 1) { modelADoc.delete() }
        verify(exactly = 1) { modelAJsonDoc.delete() }
        verify(exactly = 0) { modelBDoc.delete() }
    }
}
