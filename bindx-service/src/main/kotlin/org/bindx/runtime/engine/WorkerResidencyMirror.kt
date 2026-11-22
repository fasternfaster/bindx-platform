package org.bindx.runtime.engine

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.bindx.core.Modality

/**
 * Daemon-side mirror of worker residency. Hub chrome, keep-warm, and the Spoke parking strip
 * read these flags. Idle status does not clear them. TEXT stays on [LifecycleManager].
 */
class WorkerResidencyMirror {
    val stt = AtomicBoolean(false)
    val tts = AtomicBoolean(false)
    val image = AtomicBoolean(false)

    /** The diffusion model the worker holds, named in the keep-warm notification. */
    val imageModelId = AtomicReference<String?>(null)

    /** STT or TTS loaded in the worker. IMAGE goes through [markImage]; TEXT is not tracked here. */
    fun mark(kind: String) {
        when (kind.uppercase()) {
            ResidencyEviction.STT -> {
                stt.set(true)
                if (webApiModality.get()?.equals(Modality.STT, ignoreCase = true) == true) {
                    clearWebApi()
                }
            }
            ResidencyEviction.TTS -> {
                tts.set(true)
                if (webApiModality.get()?.equals(Modality.TTS, ignoreCase = true) == true) {
                    clearWebApi()
                }
            }
            else -> throw IllegalArgumentException("mark($kind): IMAGE uses markImage, TEXT is LifecycleManager's")
        }
    }

    fun markImage(modelId: String) {
        imageModelId.set(modelId)
        image.set(true)
        if (webApiModality.get()?.equals(Modality.TEXT_TO_IMAGE, ignoreCase = true) == true) {
            clearWebApi()
        }
    }

    /** TEXT is intentionally a no-op. ALL clears every flag this mirror owns. */
    fun clearKind(kind: String) {
        when (kind.uppercase()) {
            ResidencyEviction.STT -> stt.set(false)

            ResidencyEviction.TTS -> tts.set(false)

            ResidencyEviction.IMAGE -> {
                image.set(false)
                imageModelId.set(null)
            }

            "ALL" -> clear()
        }
    }

    /** Worker engines resident besides text, as [ResidencyEviction] kinds. */
    fun residentKinds(): Set<String> = buildSet {
        if (image.get()) add(ResidencyEviction.IMAGE)
        if (stt.get()) add(ResidencyEviction.STT)
        if (tts.get()) add(ResidencyEviction.TTS)
    }

    /**
     * Modality codes for IBindXService.getResidentModalities: the warm text model ([textLoaded],
     * owned by [LifecycleManager]) plus the worker engines this mirror tracks.
     */
    companion object {
        const val COUPLED_PREFIX = "COUPLED:"
        const val WEB_API_PREFIX = "WEB_API:"
    }

    /** Web API model currently selected / active. */
    val webApiModelId = AtomicReference<String?>(null)
    val webApiModality = AtomicReference<String?>(null)

    fun markWebApi(modelId: String, modality: String) {
        webApiModelId.set(modelId)
        webApiModality.set(modality.ifBlank { Modality.TEXT_LLM })
    }

    fun clearWebApi() {
        webApiModelId.set(null)
        webApiModality.set(null)
    }

    fun residentModalities(textLoaded: Boolean): List<String> = buildList {
        if (textLoaded) add(Modality.TEXT_LLM)
        if (image.get()) add(Modality.TEXT_TO_IMAGE)
        if (stt.get()) add(Modality.STT)
        if (tts.get()) add(Modality.TTS)
        val cloudModel = webApiModelId.get()
        if (cloudModel != null) {
            val mod = webApiModality.get() ?: Modality.TEXT_LLM
            add("$WEB_API_PREFIX$mod")
        }
    }

    /**
     * Extra residency entry naming every modality the resident text model serves itself (LFM3-Omni:
     * "COUPLED:TEXT_LLM,VISION,VIDEO,STT,TTS"), so Spoke can draw them inside one border. Null for a
     * single-modality model.
     */
    fun coupledEntry(modalitiesCsv: String?): String? {
        val tags = modalitiesCsv.orEmpty().split(',').map { it.trim().uppercase() }.filter { it.isNotBlank() }.distinct()
        return if (tags.size > 1) COUPLED_PREFIX + tags.joinToString(",") else null
    }

    /**
     * Keep-warm notification text naming every resident, text first:
     * "gemma-4-E2B-it + sd15-qnn kept ready". Nothing resident fails fast.
     */
    fun keptReadyLabel(textModelId: String?): String {
        val names = buildList {
            if (textModelId != null) add(textModelId)
            if (image.get()) add(imageModelId.get() ?: error("IMAGE resident without a model id"))
            if (stt.get()) add("speech-to-text")
            if (tts.get()) add("voice")
        }
        check(names.isNotEmpty()) { "keptReadyLabel with nothing resident" }
        return names.joinToString(" + ") + " kept ready"
    }

    fun clear() {
        stt.set(false)
        tts.set(false)
        image.set(false)
        imageModelId.set(null)
        clearWebApi()
    }
}
