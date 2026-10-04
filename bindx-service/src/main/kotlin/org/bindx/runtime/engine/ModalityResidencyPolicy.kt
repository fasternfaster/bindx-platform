package org.bindx.runtime.engine

/**
 * RAM-aware modality co-residency (`ENG-07.2`).
 *
 * Hub keeps LLM and diffusion resident in parallel when free RAM allows.
 * Unload the other modality only when needed to fit the next load / avoid OOM.
 *
 * Thresholds mirror the shipping image-path gate and diffusion footprint heuristic
 * documented in docs/spec/SPEC_ENG.md (ENG-07.2).
 */
enum class ModalityEvictAction {
    /** Keep the other modality resident. */
    KEEP,

    /** Unload the other modality to free headroom. */
    EVICT,
}

data class ModalityResidencySnapshot(
    val availMemBytes: Long,
    val totalMemBytes: Long = 0L,
    val lowMemory: Boolean = false,
    /** Bytes we still need to bring in (0 when the target model is already warm). */
    val bytesToLoad: Long = 0L,
    /** Heuristic resident size of the modality that could be evicted (0 if none). */
    val otherResidentBytes: Long = 0L,
)

data class ModalityResidencyDecision(
    val action: ModalityEvictAction,
    val reason: String,
)

object ModalityResidencyPolicy {
    const val TAG = "ModalityResidency"

    const val TARGET_HEADROOM_RATIO: Double = 0.20
    const val MIN_TARGET_HEADROOM_BYTES: Long = 600L * 1024 * 1024

    /** QNN SD1.5 diffusion weights + workspace heuristic (~1.2 GB). */
    const val DIFFUSION_FOOTPRINT_BYTES: Long = 1200L * 1024 * 1024

    fun targetHeadroom(totalMemBytes: Long): Long {
        return maxOf((totalMemBytes * TARGET_HEADROOM_RATIO).toLong(), MIN_TARGET_HEADROOM_BYTES)
    }

    fun permissibleFootprint(availMemBytes: Long, totalMemBytes: Long): Long {
        return availMemBytes - targetHeadroom(totalMemBytes)
    }

    fun decide(snap: ModalityResidencySnapshot): ModalityResidencyDecision {
        if (snap.otherResidentBytes <= 0L) {
            return ModalityResidencyDecision(
                ModalityEvictAction.KEEP,
                "no other modality resident",
            )
        }
        if (snap.lowMemory) {
            return ModalityResidencyDecision(
                ModalityEvictAction.EVICT,
                "lowMemory=true",
            )
        }
        val targetHeadroom = targetHeadroom(snap.totalMemBytes)
        val permissible = snap.availMemBytes - targetHeadroom
        if (snap.availMemBytes < targetHeadroom) {
            return ModalityResidencyDecision(
                ModalityEvictAction.EVICT,
                "availMem=${snap.availMemBytes} below target headroom $targetHeadroom",
            )
        }
        // Already warm target (bytesToLoad == 0): keep when above target headroom floor.
        if (snap.bytesToLoad <= 0L) {
            return if (permissible >= 0L) {
                ModalityResidencyDecision(
                    ModalityEvictAction.KEEP,
                    "availMem=${snap.availMemBytes} >= target headroom $targetHeadroom (warm target)",
                )
            } else {
                ModalityResidencyDecision(
                    ModalityEvictAction.EVICT,
                    "availMem=${snap.availMemBytes} below target headroom $targetHeadroom (warm target)",
                )
            }
        }
        // Cold load: keep other modality if permissible footprint fits candidate load.
        if (permissible >= snap.bytesToLoad) {
            return ModalityResidencyDecision(
                ModalityEvictAction.KEEP,
                "permissibleFootprint=$permissible fits candidate=${snap.bytesToLoad} without eviction",
            )
        }
        // Evicting other may free enough to fit.
        if (permissible + snap.otherResidentBytes >= snap.bytesToLoad) {
            return ModalityResidencyDecision(
                ModalityEvictAction.EVICT,
                "permissibleFootprint=$permissible need=${snap.bytesToLoad}; evict other=${snap.otherResidentBytes} to fit",
            )
        }
        return ModalityResidencyDecision(
            ModalityEvictAction.EVICT,
            "permissibleFootprint=$permissible still tight even after other=${snap.otherResidentBytes} (need=${snap.bytesToLoad})",
        )
    }
}
