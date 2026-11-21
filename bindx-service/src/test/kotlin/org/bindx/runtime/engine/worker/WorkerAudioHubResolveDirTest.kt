package org.bindx.runtime.engine.worker

import android.content.Context
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.bindx.runtime.engine.SherpaSttEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkerAudioHubResolveDirTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newHub(
        roots: List<File>,
        favoriteModelId: () -> String? = { null },
    ): WorkerAudioHub = WorkerAudioHub(
        context = mockk<Context>(relaxed = true),
        scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob()),
        engines = { SherpaSttEngine() },
        modelRoots = roots,
        favoriteModelId = favoriteModelId,
    )

    @Test
    fun unnamedRequestScansModelRootsAtDepthOneAndTwoWithoutHardcodedNames() {
        val root = tempFolder.newFolder("models")
        val emptyDir = File(root, "aaa-not-stt").apply { mkdirs() }
        assertTrueDir(emptyDir)
        val nestedVendor = File(root, "custom-vendor").apply { mkdirs() }
        val customPack = File(nestedVendor, "arbitrary-pack-name").apply { mkdirs() }
        File(customPack, "tokens.txt").writeText("a 0\n")

        val resolved = newHub(listOf(root)).resolveDir(null)
        assertEquals(customPack.canonicalFile, resolved?.canonicalFile)
    }

    @Test
    fun unnamedRequestPrefersFavoriteOverAlphabeticallyEarlierFolder() {
        val root = tempFolder.newFolder("models-fav")
        val alphaPack = File(root, "alpha-sherpa").apply { mkdirs() }
        File(alphaPack, "tokens.txt").writeText("a 0\n")
        val zebraPack = File(root, "zebra-sherpa").apply { mkdirs() }
        File(zebraPack, "tokens.txt").writeText("a 0\n")

        val resolved = newHub(listOf(root), favoriteModelId = { "zebra-sherpa" }).resolveDir(null)
        assertEquals(zebraPack.canonicalFile, resolved?.canonicalFile)
    }

    @Test
    fun explicitlyNamedMissingModelReturnsNullEvenWhenOtherStreamingFoldersExist() {
        val root = tempFolder.newFolder("models-named")
        val existing = File(root, "existing-sherpa").apply { mkdirs() }
        File(existing, "tokens.txt").writeText("a 0\n")

        val resolved = newHub(listOf(root), favoriteModelId = { "existing-sherpa" }).resolveDir("does-not-exist")
        assertNull(resolved)
    }

    private fun assertTrueDir(dir: File) {
        org.junit.Assert.assertTrue(dir.isDirectory)
    }
}
