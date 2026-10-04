package org.bindx.runtime.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityResidencyPolicyTest {
    @Test
    fun keepWhenNoOtherResident() {
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(availMemBytes = 500L * 1024 * 1024, otherResidentBytes = 0),
            )
        assertEquals(ModalityEvictAction.KEEP, d.action)
    }

    @Test
    fun evictOnLowMemoryEvenIfAvailLooksHigh() {
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 3L * 1024 * 1024 * 1024,
                    totalMemBytes = 8L * 1024 * 1024 * 1024,
                    lowMemory = true,
                    bytesToLoad = 0,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
        assertTrue(d.reason.contains("lowMemory"))
    }

    @Test
    fun warmTargetKeepsWhenAboveHeadroom() {
        // 8 GB RAM, targetHeadroom = max(1.6GB, 600MB) = 1.6GB. avail = 2GB >= 1.6GB -> KEEP
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 2L * 1024 * 1024 * 1024,
                    totalMemBytes = 8L * 1024 * 1024 * 1024,
                    bytesToLoad = 0,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.KEEP, d.action)
    }

    @Test
    fun warmTargetEvictsWhenBelowHeadroom() {
        // 8 GB RAM, targetHeadroom = 1.6GB. avail = 800MB < 1.6GB -> EVICT
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 800L * 1024 * 1024,
                    totalMemBytes = 8L * 1024 * 1024 * 1024,
                    bytesToLoad = 0,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
    }

    @Test
    fun coldLoadKeepsWhenPermissibleFitsNeed() {
        // 12 GB RAM flagship, targetHeadroom = 2.4GB. avail = 4.0GB -> permissible = 1.6GB.
        // candidate model = 1.2GB <= 1.6GB -> KEEP!
        val model = 1200L * 1024 * 1024
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 4L * 1024 * 1024 * 1024,
                    totalMemBytes = 12L * 1024 * 1024 * 1024,
                    bytesToLoad = model,
                    otherResidentBytes = 2000L * 1024 * 1024, // resident 2GB LLM
                ),
            )
        assertEquals(ModalityEvictAction.KEEP, d.action)
        assertTrue(d.reason.contains("fits candidate"))
    }

    @Test
    fun coldLoadEvictsWhenNeedExceedsPermissibleButFitsAfterEvict() {
        // 8 GB RAM, targetHeadroom = 1.6GB. avail = 2.0GB -> permissible = 400MB.
        // candidate model = 1.2GB > 400MB. evicting other (1.5GB): 400MB + 1.5GB = 1.9GB >= 1.2GB -> EVICT to fit
        val model = 1200L * 1024 * 1024
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 2000L * 1024 * 1024,
                    totalMemBytes = 8L * 1024 * 1024 * 1024,
                    bytesToLoad = model,
                    otherResidentBytes = 1500L * 1024 * 1024,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
        assertTrue(d.reason.contains("evict other"))
    }

    @Test
    fun coldLoadEvictsWhenStillTightAfterEvict() {
        // 6 GB RAM, targetHeadroom = 1.2GB. avail = 1.3GB -> permissible = 100MB.
        // candidate model = 2.0GB. other = 500MB -> permissible + other = 600MB < 2.0GB -> EVICT
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 1300L * 1024 * 1024,
                    totalMemBytes = 6L * 1024 * 1024 * 1024,
                    bytesToLoad = 2000L * 1024 * 1024,
                    otherResidentBytes = 500L * 1024 * 1024,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
        assertTrue(d.reason.contains("still tight"))
    }
}
