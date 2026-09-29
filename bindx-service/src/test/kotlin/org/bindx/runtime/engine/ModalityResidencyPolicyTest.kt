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
                    lowMemory = true,
                    bytesToLoad = 0,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
        assertTrue(d.reason.contains("lowMemory"))
    }

    @Test
    fun warmTargetKeepsWhenAboveCoresidencyFloor() {
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 2L * 1024 * 1024 * 1024,
                    bytesToLoad = 0,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.KEEP, d.action)
    }

    @Test
    fun warmTargetEvictsWhenBelowCoresidencyFloor() {
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 800L * 1024 * 1024,
                    bytesToLoad = 0,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
    }

    @Test
    fun coldLoadKeepsWhenAvailFitsNeed() {
        val model = 900L * 1024 * 1024
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 2L * 1024 * 1024 * 1024,
                    bytesToLoad = model,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.KEEP, d.action)
    }

    @Test
    fun coldLoadEvictsWhenNeedExceedsAvailButFitsAfterEvict() {
        val model = 1600L * 1024 * 1024 // need=2.0GB; avail+other=2.1GB → EVICT to fit
        val d =
            ModalityResidencyPolicy.decide(
                ModalityResidencySnapshot(
                    availMemBytes = 900L * 1024 * 1024,
                    bytesToLoad = model,
                    otherResidentBytes = ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES,
                ),
            )
        assertEquals(ModalityEvictAction.EVICT, d.action)
        assertTrue(d.reason.contains("evict other"))
    }
}
