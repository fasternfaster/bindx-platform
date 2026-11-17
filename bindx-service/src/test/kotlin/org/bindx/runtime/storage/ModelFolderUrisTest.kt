package org.bindx.runtime.storage

import java.io.File
import org.bindx.core.Modality
import org.bindx.runtime.engine.DiffusionPackPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFolderUrisTest {
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FLLM%20Models"
    private val folderId = "primary%3ADocuments%2FLLM%20Models%2Fsd15-qnn"

    @Test
    fun encodedDocumentFileKeepsTheModelFolder() {
        val file = "$tree/document/$folderId%2Ftext_encoder.bin"
        val parent = ModelFolderUris.parentDirectoryUri(file)
        assertEquals("$tree/document/$folderId", parent)
        assertFalse(parent.endsWith("/document"))
        assertEquals(
            File("/sdcard", "Documents/LLM Models/sd15-qnn").path,
            DiffusionPackPath.directory(parent),
        )
    }

    @Test
    fun fileUriDropsOnlyTheFileName() {
        val parent = ModelFolderUris.parentDirectoryUri(
            "file:///sdcard/Documents/LLM%20Models/sd15-qnn/metadata.json",
        )
        assertEquals("file:///sdcard/Documents/LLM%20Models/sd15-qnn", parent)
    }

    @Test
    fun manifestPackStoresTheFolderNotTheDocumentRoot() {
        val dirKey = "decoded/sd15-qnn"
        val json = """
            {"manifest_version":1,"id":"stable_diffusion_v1_5","display_name":"Stable-Diffusion-v1.5","modality":"TEXT_TO_IMAGE","engine":"QNN","entry_points":{"text_encoder":"text_encoder.bin","unet":"unet.bin","vae":"vae.bin"}}
        """.trim()
        fun file(name: String) = ScannedFile(
            name = name,
            length = 10,
            uriString = "$tree/document/$folderId%2F$name",
            parentDirName = "sd15-qnn",
            dirKey = dirKey,
            openStream = { if (name == "bindx.json") json.byteInputStream() else null },
        )
        val info = ManifestPackGrouper.group(
            listOf(file("bindx.json"), file("text_encoder.bin"), file("unet.bin"), file("vae.bin")),
        ).values.single()
        assertEquals("$tree/document/$folderId", info.directoryUri)
        assertTrue(info.complete)
        assertEquals(Modality.TEXT_TO_IMAGE, info.modality)
    }
}
