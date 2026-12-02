package org.bindx.runtime.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live speech-in comes from the pack's headers (SPEC STT-05.2): the encoder decides, the chat template does
 * not, and an unreadable header is not live.
 */
class LiveSpeechInTest {
    private fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    private fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return le(8) { putLong(b.size.toLong()) } + b
    }

    /** One GGUF key-value. Type 8 is a string, 7 a bool, 9 an array. */
    private class Kv(val key: String, val type: Int, val value: ByteArray)

    private fun gguf(vararg kv: Kv): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(le(4) { putInt(0x46554747) })
        out.write(le(4) { putInt(3) })
        out.write(le(8) { putLong(0) })
        out.write(le(8) { putLong(kv.size.toLong()) })
        kv.forEach {
            out.write(str(it.key))
            out.write(le(4) { putInt(it.type) })
            out.write(it.value)
        }
        return out.toByteArray()
    }

    private fun s(key: String, v: String) = Kv(key, 8, str(v))
    private fun b(key: String, v: Boolean) = Kv(key, 7, byteArrayOf(if (v) 1 else 0))
    private fun tags(vararg v: String): Kv {
        val out = ByteArrayOutputStream()
        out.write(le(4) { putInt(8) })
        out.write(le(8) { putLong(v.size.toLong()) })
        v.forEach { out.write(str(it)) }
        return Kv("general.tags", 9, out.toByteArray())
    }

    private fun folder(name: String, weights: ByteArray?, projector: ByteArray?): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "live-$name-${System.nanoTime()}")
        dir.mkdirs()
        dir.deleteOnExit()
        weights?.let { File(dir, "LFM3-Audio-2B-Q4_K_M.gguf").writeBytes(it) }
        projector?.let { File(dir, "mmproj-LFM3-Audio-2B-F16.gguf").writeBytes(it) }
        return dir
    }

    @Test
    fun lfm3AudioFolderIsLive() {
        val dir = folder(
            "audio",
            gguf(s("general.architecture", "lfm3"), tags("audio", "lfm3-audio")),
            gguf(s("general.architecture", "clip"), b("clip.has_audio_encoder", true)),
        )
        assertTrue(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun omniFolderIsLiveTooWithoutAnAsrTemplate() {
        // The point of the measurement: LFM3-Omni ships no asr chat template and still streams.
        val dir = folder(
            "omni",
            gguf(s("general.architecture", "lfm3"), tags("lfm3-omni")),
            gguf(
                s("general.architecture", "clip"),
                b("clip.has_audio_encoder", true),
                b("clip.has_vision_encoder", true),
            ),
        )
        assertTrue(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun projectorWithoutAudioEncoderIsNotLive() {
        val dir = folder(
            "visiononly",
            gguf(s("general.architecture", "lfm3"), tags("audio")),
            gguf(b("clip.has_audio_encoder", false)),
        )
        assertFalse(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun textVariantIsNotLive() {
        val dir = folder(
            "text",
            gguf(s("general.architecture", "lfm3"), tags("text")),
            gguf(b("clip.has_audio_encoder", true)),
        )
        assertFalse(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun missingOrUnreadableHeadersAreNotLive() {
        assertFalse(LiveSpeechIn.isLive(folder("empty", null, null)))
        assertFalse(LiveSpeechIn.isLive(folder("noweight", null, gguf(b("clip.has_audio_encoder", true)))))
        assertFalse(
            LiveSpeechIn.isLive(folder("junk", byteArrayOf(1, 2, 3, 4), gguf(b("clip.has_audio_encoder", true)))),
        )
    }

    @Test
    fun weightsAndProjectorAreSplitByNameNotByModelName() {
        val dir = folder("split", gguf(s("general.architecture", "lfm3")), gguf(b("clip.has_audio_encoder", true)))
        assertEquals("LFM3-Audio-2B-Q4_K_M.gguf", LiveSpeechIn.weightsFile(dir)?.name)
        assertEquals("mmproj-LFM3-Audio-2B-F16.gguf", LiveSpeechIn.projectorFile(dir)?.name)
    }

    @Test
    fun gemma4aProjectorIsLiveRegardlessOfModelName() {
        val dir = folder(
            "gemma4a",
            gguf(s("general.architecture", "gemma4")),
            gguf(
                s("general.architecture", "clip"),
                s("clip.projector_type", "gemma4a"),
                b("clip.has_audio_encoder", true),
            ),
        )
        assertTrue(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun mixedVisionAndAudioProjectorUsesAudioProjectorType() {
        val dir = folder(
            "gemma4va",
            gguf(s("general.architecture", "gemma4")),
            gguf(
                s("general.architecture", "clip"),
                s("clip.projector_type", "gemma4v"),
                s("clip.audio.projector_type", "gemma4a"),
                b("clip.has_vision_encoder", true),
                b("clip.has_audio_encoder", true),
            ),
        )
        assertTrue(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun lfm3aProjectorIsLiveRegardlessOfWeightsArch() {
        val dir = folder(
            "lfm3a",
            gguf(s("general.architecture", "custom_arch")),
            gguf(
                s("general.architecture", "clip"),
                s("clip.projector_type", "lfm3a"),
                b("clip.has_audio_encoder", true),
            ),
        )
        assertTrue(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun nonStreamingAudioProjectorTypeIsNotLive() {
        val dir = folder(
            "qwen2a",
            gguf(s("general.architecture", "qwen2")),
            gguf(
                s("general.architecture", "clip"),
                s("clip.projector_type", "qwen2a"),
                b("clip.has_audio_encoder", true),
            ),
        )
        assertFalse(LiveSpeechIn.isLive(dir))
    }

    @Test
    fun liteRtAudioEncoderHeaderDetection() {
        val withAudio = "LITERTLM...tf_lite_audio_encoder_hw...tf_lite_vision...".toByteArray(Charsets.ISO_8859_1)
        val withoutAudio = "LITERTLM...tf_lite_vision_adapter...tf_lite_aux...".toByteArray(Charsets.ISO_8859_1)
        assertTrue(LiveSpeechIn.hasLiteRtAudioEncoder(withAudio.inputStream()))
        assertFalse(LiveSpeechIn.hasLiteRtAudioEncoder(withoutAudio.inputStream()))
    }
}
