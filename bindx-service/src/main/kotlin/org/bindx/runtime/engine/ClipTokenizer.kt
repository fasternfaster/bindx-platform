package org.bindx.runtime.engine

/**
 * OpenAI CLIP BPE tokenizer (SD 1.x vocabulary, BOS 49406, EOS/pad 49407), the same native
 * implementation the QNN context-bin path uses. Lives in libbindx_qnn.
 */
object ClipTokenizer {
    const val MAX_LEN = 77

    init {
        System.loadLibrary("bindx_qnn")
    }

    fun encode(prompt: String, maxLen: Int = MAX_LEN): IntArray = encodeNative(prompt, maxLen)

    private external fun encodeNative(prompt: String, maxLen: Int): IntArray
}
