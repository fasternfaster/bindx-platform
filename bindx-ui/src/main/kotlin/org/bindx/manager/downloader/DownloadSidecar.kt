package org.bindx.manager.downloader

import org.bindx.manager.ui.model.CatalogModel
import org.bindx.runtime.common.ModelFileIdentity
import org.json.JSONObject

/** Sidecar written beside a Model Manager download. Keeps the Hugging Face repo. */
internal fun downloadSidecarJson(model: CatalogModel): String {
    val url = model.downloadUrl.trim()
    val repo = model.hfRepo.trim().trim('/').ifBlank { ModelFileIdentity.repoFromDownloadUrl(url) }
    return JSONObject().apply {
        put("id", model.id)
        put("display_name", model.name)
        put("modality", model.modalityCode)
        put("tier", model.tier)
        put("context_window", if (model.modalityCode == "TEXT_TO_IMAGE") 77 else 2048)
        put(
            "engine",
            when (model.modalityCode) {
                "TEXT_TO_IMAGE" -> "STABLE_DIFFUSION_CPP"
                "STT" -> "WHISPER_CPP"
                "TTS" -> if (model.isPackage) "PHONON_ONNX" else "PIPER"
                else -> "LLAMA_CPP"
            },
        )
        if (repo.isNotBlank()) put("hf_repo", repo)
        if (url.isNotBlank()) put("download_url", url)
    }.toString()
}
