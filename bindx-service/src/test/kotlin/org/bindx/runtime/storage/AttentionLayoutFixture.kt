package org.bindx.runtime.storage

/**
 * Hybrid layer mix shared by the GGUF reader test and the context-budget test.
 * `c` is conv (no KV), `f` is full attention, `s` is sliding window.
 */
internal val hybridLayerKinds: List<String> = listOf(
    "c", "c",
    "f", "c", "s", "c",
    "f", "c", "s", "c",
    "f", "c", "s", "c",
    "f", "c", "s", "c",
    "f", "c", "s", "c",
    "f", "c",
)
