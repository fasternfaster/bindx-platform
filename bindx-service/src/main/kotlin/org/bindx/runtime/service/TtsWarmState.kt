package org.bindx.runtime.service

/**
 * Shared warm Piper OrtSession voice id across TEXT_LLM and TTS paths.
 * Unload only on new LLM load, idle timeout, cancel, voice change, or failure.
 */
internal class TtsWarmState {
    @Volatile
    var modelId: String? = null
}
