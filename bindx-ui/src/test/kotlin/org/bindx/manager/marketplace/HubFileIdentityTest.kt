package org.bindx.manager.marketplace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HubFileIdentityTest {
    private val gemma = "a".repeat(64)
    private val other = "b".repeat(64)

    @Test
    fun theMostDownloadedHashMatchIsTheRepo() {
        val candidates = listOf(
            HubFileIdentity.Candidate("small/gemma", 10, "sha256:$gemma"),
            HubFileIdentity.Candidate("popular/gemma", 90, gemma.uppercase()),
            HubFileIdentity.Candidate("other/gemma", 500, other),
        )
        assertEquals("popular/gemma", HubFileIdentity.bestMatch(gemma, candidates)?.repoId)
    }

    @Test
    fun aDifferentHashIsNotARepo() {
        val candidates = listOf(HubFileIdentity.Candidate("other/gemma", 500, other))
        assertNull(HubFileIdentity.bestMatch("a".repeat(64), candidates))
    }

    @Test
    fun searchResultsAreRepoIds() {
        val json = """[{"id":"acme/gemma-gguf","downloads":12},{"id":"not-a-repo","downloads":3}]"""
        val parsed = HubFileIdentity.parseSearch(json)
        assertEquals(1, parsed.size)
        assertEquals("acme/gemma-gguf", parsed.single().repoId)
        assertEquals(12, parsed.single().downloads)
    }
}
