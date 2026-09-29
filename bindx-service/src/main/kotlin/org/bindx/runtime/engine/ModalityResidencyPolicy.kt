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

    /**
     * Below this availMem (or when [ModalityResidencySnapshot.lowMemory]), prefer eviction
     * even if a rough fit calculation would pass — matches prior TEXT_TO_IMAGE staging.
     */
    const val CORESIDENCY_MIN_AVAIL_BYTES: Long = 1500L * 1024 * 1024

    /** QNN SD1.5 diffusion weights + workspace heuristic (~1.2 GB). */
    const val DIFFUSION_FOOTPRINT_BYTES: Long = 1200L * 1024 * 1024

    /** Extra cushion beyond [bytesToLoad] so mmap/KV/scratch do not immediately OOM. */
    const val LOAD_SAFETY_MARGIN_BYTES: Long = 400L * 1024 * 1024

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
        val need = snap.bytesToLoad + LOAD_SAFETY_MARGIN_BYTES
        // Already warm target (bytesToLoad == 0): keep when above co-residency floor.
        if (snap.bytesToLoad <= 0L) {
            return if (snap.availMemBytes >= CORESIDENCY_MIN_AVAIL_BYTES) {
                ModalityResidencyDecision(
                    ModalityEvictAction.KEEP,
                    "availMem=${snap.availMemBytes} >= coresidency floor $CORESIDENCY_MIN_AVAIL_BYTES (warm target)",
                )
            } else {
                ModalityResidencyDecision(
                    ModalityEvictAction.EVICT,
                    "availMem=${snap.availMemBytes} below coresidency floor $CORESIDENCY_MIN_AVAIL_BYTES (warm target)",
                )
            }
        }
        // Cold load: keep other modality only if free RAM already fits load + safety.
        if (snap.availMemBytes >= need && snap.availMemBytes >= CORESIDENCY_MIN_AVAIL_BYTES) {
            return ModalityResidencyDecision(
                ModalityEvictAction.KEEP,
                "availMem=${snap.availMemBytes} fits need=$need without eviction",
            )
        }
        // Evicting other may free enough to fit.
        if (snap.availMemBytes + snap.otherResidentBytes >= need) {
            return ModalityResidencyDecision(
                ModalityEvictAction.EVICT,
                "availMem=${snap.availMemBytes} need=$need; evict other=${snap.otherResidentBytes} to fit",
            )
        }
        return ModalityResidencyDecision(
            ModalityEvictAction.EVICT,
            "availMem=${snap.availMemBytes} still tight even after other=${snap.otherResidentBytes} (need=$need)",
        )
    }
}
