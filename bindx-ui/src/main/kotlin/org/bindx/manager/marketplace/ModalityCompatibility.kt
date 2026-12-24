package org.bindx.manager.marketplace

import org.json.JSONArray
import org.json.JSONObject

/**
 * What the current BindX runtimes open, and the Hugging Face list queries that
 * stayed inside that set on 2026-11-09 (`AST-03.3.1`).
 *
 * A list query names a page of repositories. A repository is a hit only when
 * [acceptReason] matches a file those runtimes load on [deviceSoc]. An empty
 * [queries] list means the modality is not queried.
 */
object ModalityCompatibility {
    const val TEXT = "TEXT_LLM"
    const val VISION = "VISION"
    const val STT = "STT"
    const val TTS = "TTS"
    const val TEXT_TO_IMAGE = "TEXT_TO_IMAGE"
    const val IMAGE_EDIT = "IMAGE_EDIT"

    /**
     * `general.architecture` values llama.cpp in this tree can run as a text model.
     * Left out: clip projectors, embedding and encoder-only BERT, OCR, wavtokenizer,
     * eagle3 and dflash draft heads, and qwen3tts / pockettts (speech-out here is LFM3).
     */
    private val TEXT_ARCH =
        setOf(
            "llama", "llama4", "deci", "falcon", "grok", "gpt2", "gptj", "gptneox", "mpt",
            "baichuan", "starcoder", "refact", "bloom", "stablelm", "qwen", "qwen2", "qwen2moe",
            "qwen2vl", "sensenova_u1", "qwen3", "flint", "qwen3moe", "qwen3next", "qwen3vl",
            "qwen3vlmoe", "qwen35", "qwen35moe", "clef", "vllm-decision2", "qwen4exp", "phi2",
            "phi3", "phimoe", "plamo", "plamo2", "plamo3", "codeshell", "orion", "internlm2",
            "minicpm", "minicpm3", "gemma", "gemma2", "gemma3", "gemma3n", "gemma4",
            "gemma4-assistant", "starcoder2", "mamba", "mamba2", "maple", "jamba", "falcon-h1",
            "xverse", "command-r", "cohere2", "cohere2moe", "dbrx", "olmo", "olmo2", "olmoe",
            "muse-glimmer", "muse-spark", "openelm", "arctic", "deepseek", "deepseek2",
            "deepseek32", "deepseek4", "deepseek41", "chatglm", "glm4", "glm4moe", "glm-dsa",
            "bitnet", "t5", "jais", "jais2", "nemotron", "nemotron_h", "nemotron_h_moe",
            "exaone", "exaone4", "exaone-moe", "rwkv6", "rwkv6qwen2", "rwkv7", "arwkv7",
            "granite", "granitemoe", "granitehybrid", "graniteswitch", "granite_swa",
            "chameleon", "plm", "bailingmoe", "bailingmoe2", "bailingmoe3", "dots1",
            "dots3note", "arcee", "afmoe", "laguna", "ernie4_5", "ernie4_5-moe", "hunyuan-moe",
            "hunyuan-dense", "hunyuan_vl", "hy_v3", "hy_v4", "smollm3", "gpt-oss", "lfm2",
            "lfm2moe", "lfm3", "dream", "smallthinker", "llada", "llada-moe", "seed_oss",
            "grovemoe", "apertus", "minimax-01", "hrm_text", "minimax-m2", "minimax-m3",
            "cogvlm", "rnd1", "pangu-embedded", "mistral3", "mistral4", "mimo2", "step35",
            "spark2_5", "maincoder", "maion-coder", "kimi-linear", "kimi-k3", "glm5-next",
            "talkie", "mellum", "aion", "nanbeige", "k2-horizon", "beam", "kolibri1",
            "bienenelfe1", "dory2", "glm-loop", "quark", "nemochonk", "clef2",
        )

    private val STANDARD_QUANTS =
        listOf(
            "q2_k", "q3_k", "q4_0", "q4_1", "q4_k", "q5_0", "q5_1", "q5_k", "q6_k", "q8_0",
            "bf16", "f16", "iq1", "iq2", "iq3", "iq4",
        )

    /** Same flagship ids as [org.bindx.runtime.engine.HardwareAssetMatrix]. */
    private val FLAGSHIP = setOf("SM8550", "SM8650", "SM8750")

    private val INPAINT_GRAPHS =
        listOf(
            "text_encoder_npu/model.onnx",
            "vae_encoder_npu/model.onnx",
            "unet/model.onnx",
            "vae_decoder_npu/model.onnx",
        )

    fun queries(modality: String): List<HubQuery> = when (modality) {
        TEXT -> listOf(
            HubQuery(pipelineTag = "text-generation", filters = listOf("gguf")),
            HubQuery(filters = listOf("litertlm")),
        )

        VISION -> listOf(
            HubQuery(pipelineTag = "image-text-to-text", filters = listOf("gguf")),
            HubQuery(pipelineTag = "image-text-to-text", filters = listOf("litertlm")),
        )

        STT -> listOf(
            HubQuery(pipelineTag = "automatic-speech-recognition", filters = listOf("whisper.cpp")),
            HubQuery(pipelineTag = "automatic-speech-recognition", filters = listOf("sherpa-onnx")),
        )

        TTS -> listOf(
            HubQuery(pipelineTag = "text-to-speech", filters = listOf("piper")),
            HubQuery(search = "LFM3", filters = listOf("gguf")),
        )

        else -> emptyList()
    }

    fun isQueried(modality: String): Boolean = queries(modality).isNotEmpty()

    /** True when [architecture] is a graph this runtime opens as a text model. */
    internal fun isTextArchitecture(architecture: String): Boolean = architecture.trim().lowercase() in TEXT_ARCH

    /**
     * Why [record] is a file this runtime can load for [modality] on [deviceSoc],
     * or null when it is not a hit.
     */
    fun acceptReason(modality: String, record: HubModelRecord, deviceSoc: String): String? = when (modality) {
        TEXT -> textReason(record, deviceSoc)
        VISION -> visionReason(record, deviceSoc)
        STT -> sttReason(record)
        TTS -> ttsReason(record, deviceSoc)
        TEXT_TO_IMAGE -> imageReason(record, deviceSoc)
        IMAGE_EDIT -> inpaintReason(record, deviceSoc)
        else -> null
    }

    fun recordFromJson(json: JSONObject): HubModelRecord {
        val tags = linkedSetOf<String>()
        val tagArray = json.optJSONArray("tags") ?: JSONArray()
        for (i in 0 until tagArray.length()) {
            val tag = tagArray.optString(i)
            if (tag.isNotEmpty()) tags.add(tag)
        }
        val files = mutableListOf<String>()
        val fileSizes = mutableMapOf<String, Long>()
        val siblings = json.optJSONArray("siblings") ?: JSONArray()
        for (i in 0 until siblings.length()) {
            val sibling = siblings.optJSONObject(i) ?: continue
            val name = sibling.optString("rfilename")
            if (name.isEmpty()) continue
            files.add(name)
            val size = sibling.optLong("size", 0L)
            if (size > 0L) fileSizes[name] = size
        }
        val architecture = json.optJSONObject("gguf")?.optString("architecture").orEmpty().ifBlank { null }
        return HubModelRecord(
            repoId = json.optString("id"),
            pipelineTag = json.optString("pipeline_tag"),
            tags = tags,
            architecture = architecture,
            files = files,
            fileSizes = fileSizes,
        )
    }

    /**
     * One row per file the user can download. A pack row lists every file that
     * row needs. [ramBudgetBytes] is this phone's total memory. A file larger
     * than that, or a pack whose known sizes sum past it, does not load.
     * `Long.MAX_VALUE` skips the memory mark.
     */
    fun downloadChoices(
        record: HubModelRecord,
        deviceSoc: String,
        ramBudgetBytes: Long = Long.MAX_VALUE,
    ): List<DownloadChoice> {
        val choices = mutableListOf<DownloadChoice>()
        val used = mutableSetOf<String>()
        val sizes = record.fileSizes
        for ((_, paths) in record.files.groupBy { parentDir(it) }) {
            val bases = paths.associateBy { base(it) }
            if (sherpaPack(bases.keys.toList())) {
                val set = paths.filter { name ->
                    val leaf = base(name)
                    isTokens(leaf) || (leaf.endsWith(".onnx") && ("encoder" in leaf || "decoder" in leaf || "joiner" in leaf))
                }
                addPack(choices, used, set, STT, sizes, ramBudgetBytes)
            }
            addPiper(choices, used, bases, sizes, ramBudgetBytes)
            if ("flow_lm.onnx" in bases && "mimi_decoder.onnx" in bases) {
                addPack(
                    choices,
                    used,
                    listOf(bases.getValue("flow_lm.onnx"), bases.getValue("mimi_decoder.onnx")),
                    TTS,
                    sizes,
                    ramBudgetBytes,
                )
            }
            val soc = deviceSoc.lowercase()
            if (soc.isNotEmpty() && "tts-$soc.onnx" in bases && "tts-$soc.bin" in bases) {
                addPack(
                    choices,
                    used,
                    listOf(bases.getValue("tts-$soc.onnx"), bases.getValue("tts-$soc.bin")),
                    TTS,
                    sizes,
                    ramBudgetBytes,
                )
            }
        }

        val speech = ttsReason(record, deviceSoc) == "lfm3 speech-out"
        val vision = visionReason(record, deviceSoc)?.startsWith("mmproj") == true
        val projectors = if (speech || vision) record.files.filter { isGguf(it) && isMmproj(it) } else emptyList()
        val packModality = when {
            speech -> TTS
            vision -> VISION
            else -> TEXT
        }
        val arch = record.architecture?.lowercase()
        for (path in record.files) {
            if (path in used || !isGguf(path) || isMmproj(path)) continue
            val chip = foreignChip(base(path), deviceSoc)
            val archOk = arch != null && arch in TEXT_ARCH
            val quantOk = standardQuant(path)
            val set = listOf(path) + projectors
            val big = overMemory(set, sizes, ramBudgetBytes)
            val loads = archOk && quantOk && !chip && !big
            val note = when {
                chip -> "other chip"
                arch == null -> "architecture is missing"
                !archOk -> "architecture is not one this runtime opens"
                !quantOk -> "quant name is not one this runtime opens"
                big -> "larger than this phone's memory"
                else -> "loads"
            }
            choices += DownloadChoice(
                label = base(path),
                paths = set,
                loads = loads,
                note = note,
                modality = if (loads) packModality else TEXT,
                sizeBytes = sumSizes(set, sizes),
            )
        }

        for (path in record.files) {
            val leaf = base(path)
            if (!leaf.endsWith(".litertlm")) continue
            val chip = foreignChip(leaf, deviceSoc)
            val big = overMemory(listOf(path), sizes, ramBudgetBytes)
            choices += DownloadChoice(
                label = leaf,
                paths = listOf(path),
                loads = !chip && !big,
                note = when {
                    chip -> "other chip"
                    big -> "larger than this phone's memory"
                    else -> "loads"
                },
                modality = if (isVisionRecord(record)) VISION else TEXT,
                sizeBytes = sizes[path] ?: 0L,
            )
        }

        for (path in record.files) {
            val leaf = base(path)
            if (!leaf.endsWith(".serialized.bin")) continue
            val soc = deviceSoc.uppercase()
            val chipOk = soc in FLAGSHIP && soc.lowercase() in leaf && !foreignChip(leaf, deviceSoc)
            val big = overMemory(listOf(path), sizes, ramBudgetBytes)
            choices += DownloadChoice(
                label = leaf,
                paths = listOf(path),
                loads = chipOk && !big,
                note = when {
                    !chipOk -> "other chip"
                    big -> "larger than this phone's memory"
                    else -> "loads"
                },
                modality = TEXT,
                sizeBytes = sizes[path] ?: 0L,
            )
        }

        for (path in record.files) {
            val leaf = base(path)
            if (!leaf.startsWith("ggml-") || !leaf.endsWith(".bin")) continue
            val big = overMemory(listOf(path), sizes, ramBudgetBytes)
            choices += DownloadChoice(
                label = leaf,
                paths = listOf(path),
                loads = !big,
                note = if (big) "larger than this phone's memory" else "loads",
                modality = STT,
                sizeBytes = sizes[path] ?: 0L,
            )
        }

        return choices.sortedWith(compareBy<DownloadChoice> { if (it.loads) 0 else 1 })
    }

    /** Every sibling, in Hub order, with the same note [downloadChoices] uses. */
    fun fileMarks(
        record: HubModelRecord,
        deviceSoc: String,
        ramBudgetBytes: Long = Long.MAX_VALUE,
    ): List<FileMark> {
        val choices = downloadChoices(record, deviceSoc, ramBudgetBytes)
        val byPath = linkedMapOf<String, FileMark>()
        for (choice in choices) {
            val primary = choice.paths.first()
            byPath.putIfAbsent(primary, FileMark(primary, choice.loads, choice.note))
            for (extra in choice.paths.drop(1)) {
                val extraNote = if (choice.loads) "loads with ${base(primary)}" else choice.note
                byPath.putIfAbsent(extra, FileMark(extra, choice.loads, extraNote))
            }
        }
        for (path in record.files) {
            if (path in byPath) continue
            val note = if (foreignChip(base(path), deviceSoc)) "other chip" else "not a file this runtime opens"
            byPath[path] = FileMark(path, false, note)
        }
        return record.files.map { byPath.getValue(it) }
    }

    private fun addPack(
        choices: MutableList<DownloadChoice>,
        used: MutableSet<String>,
        paths: List<String>,
        modality: String,
        sizes: Map<String, Long>,
        ramBudgetBytes: Long,
    ) {
        if (paths.isEmpty() || paths.any { it in used }) return
        val big = overMemory(paths, sizes, ramBudgetBytes)
        choices += DownloadChoice(
            label = base(paths.first()),
            paths = paths,
            loads = !big,
            note = if (big) "larger than this phone's memory" else "loads",
            modality = modality,
            sizeBytes = sumSizes(paths, sizes),
        )
        used.addAll(paths)
    }

    private fun addPiper(
        choices: MutableList<DownloadChoice>,
        used: MutableSet<String>,
        bases: Map<String, String>,
        sizes: Map<String, Long>,
        ramBudgetBytes: Long,
    ) {
        val weights = bases.keys.filter { it.endsWith(".onnx") && !it.endsWith(".onnx.json") }
        for (weight in weights) {
            val sidecar = bases["${weight.removeSuffix(".onnx")}.onnx.json"] ?: continue
            val weightPath = bases.getValue(weight)
            if (weightPath in used || sidecar in used) continue
            addPack(choices, used, listOf(weightPath, sidecar), TTS, sizes, ramBudgetBytes)
        }
    }

    private fun overMemory(paths: List<String>, sizes: Map<String, Long>, ramBudgetBytes: Long): Boolean {
        if (ramBudgetBytes <= 0L || ramBudgetBytes == Long.MAX_VALUE) return false
        val known = paths.mapNotNull { sizes[it] }.filter { it > 0L }
        if (known.isEmpty()) return false
        return known.any { it > ramBudgetBytes } || known.sum() > ramBudgetBytes
    }

    private fun sumSizes(paths: List<String>, sizes: Map<String, Long>): Long = paths.sumOf { sizes[it] ?: 0L }

    private fun parentDir(file: String): String {
        val slash = file.lastIndexOf('/')
        return if (slash < 0) "" else file.substring(0, slash).lowercase()
    }

    private fun textReason(record: HubModelRecord, deviceSoc: String): String? {
        val arch = record.architecture?.lowercase()
        if (arch != null && arch in TEXT_ARCH && textWeights(record.files).any(::standardQuant)) {
            return "gguf $arch"
        }
        if (usableLitert(record.files, deviceSoc)) return "litertlm"
        if (serializedBin(record, deviceSoc)) return "qnn ${deviceSoc.uppercase()}"
        return null
    }

    private fun visionReason(record: HubModelRecord, deviceSoc: String): String? {
        val arch = record.architecture?.lowercase()
        val hasProjector = record.files.any { isGguf(it) && isMmproj(it) }
        if (hasProjector && arch != null && arch in TEXT_ARCH && textWeights(record.files).any(::standardQuant)) {
            return "mmproj $arch"
        }
        if (usableLitert(record.files, deviceSoc) && isVisionRecord(record)) return "litertlm vision"
        return null
    }

    private fun sttReason(record: HubModelRecord): String? {
        if (record.files.any { base(it).startsWith("ggml-") && base(it).endsWith(".bin") }) return "whisper ggml"
        if (directories(record.files).values.any(::sherpaPack)) return "sherpa"
        return null
    }

    private fun ttsReason(record: HubModelRecord, deviceSoc: String): String? {
        val dirs = directories(record.files)
        if (dirs.values.any(::piperPair)) return "piper"
        if (dirs.values.any { "flow_lm.onnx" in it && "mimi_decoder.onnx" in it }) return "phonon"
        val soc = deviceSoc.lowercase()
        if (soc.isNotEmpty() && dirs.values.any { "tts-$soc.onnx" in it && "tts-$soc.bin" in it }) {
            return "qnn tts $soc"
        }
        val arch = record.architecture?.lowercase()
        val blob = (record.repoId + " " + record.tags.joinToString(" ") + " " + record.files.joinToString(" ")).lowercase()
        if (arch == "lfm3" &&
            record.files.any { isGguf(it) && isMmproj(it) } &&
            textWeights(record.files).any(::standardQuant) &&
            ("lfm3-omni" in blob || "lfm3-audio" in blob)
        ) {
            return "lfm3 speech-out"
        }
        return null
    }

    private fun imageReason(record: HubModelRecord, deviceSoc: String): String? {
        if (!packMatchesSoc(record, deviceSoc)) return null
        val files = record.files.map { it.lowercase() }
        val hasMeta = files.any { it.endsWith("bindx.json") }
        val hasText = files.any { "text_encoder" in it && it.endsWith(".bin") }
        val hasUnet = files.any { "unet" in it && it.endsWith(".bin") }
        val hasVae = files.any { "vae" in it && it.endsWith(".bin") }
        return if (hasMeta && hasText && hasUnet && hasVae) "qnn diffusion" else null
    }

    private fun inpaintReason(record: HubModelRecord, deviceSoc: String): String? {
        if (!packMatchesSoc(record, deviceSoc)) return null
        val files = record.files.map { it.lowercase() }
        if (files.none { base(it) == "kind.txt" }) return null
        return if (INPAINT_GRAPHS.all { graph -> files.any { it.endsWith(graph) } }) "inpaint" else null
    }

    private fun packMatchesSoc(record: HubModelRecord, deviceSoc: String): Boolean {
        val soc = deviceSoc.uppercase()
        if (soc !in FLAGSHIP) return false
        val blob = (record.repoId + " " + record.files.joinToString(" ")).lowercase()
        return soc.lowercase() in blob
    }

    private fun isVisionRecord(record: HubModelRecord): Boolean {
        if (record.pipelineTag.equals("image-text-to-text", ignoreCase = true)) return true
        return record.tags.any { it.equals("image-text-to-text", ignoreCase = true) }
    }

    private fun usableLitert(files: List<String>, deviceSoc: String): Boolean = files.any { base(it).endsWith(".litertlm") && !foreignChip(base(it), deviceSoc) }

    private fun serializedBin(record: HubModelRecord, deviceSoc: String): Boolean {
        val soc = deviceSoc.uppercase()
        if (soc !in FLAGSHIP) return false
        return record.files.any { file ->
            val name = base(file)
            name.endsWith(".serialized.bin") && soc.lowercase() in name && !foreignChip(name, deviceSoc)
        }
    }

    /** A weight file named for a different chip. A name with no chip token is universal. */
    fun namesOtherChip(fileName: String, deviceSoc: String): Boolean = foreignChip(fileName, deviceSoc)

    private fun foreignChip(fileName: String, deviceSoc: String): Boolean {
        val name = fileName.lowercase()
        if ("mediatek" in name || Regex("mt\\d{4}").containsMatchIn(name)) return true
        val chips = Regex("sm\\d{4}").findAll(name).map { it.value.uppercase() }.toList()
        if (chips.isEmpty()) return false
        return deviceSoc.uppercase() !in chips
    }

    private fun textWeights(files: List<String>): List<String> = files.filter { isGguf(it) && !isMmproj(it) }

    private fun standardQuant(name: String): Boolean {
        val leaf = base(name)
        return STANDARD_QUANTS.any { leaf.contains(it) }
    }

    private fun sherpaPack(names: List<String>): Boolean {
        val enc = names.any { it.endsWith(".onnx") && "encoder" in it }
        val dec = names.any { it.endsWith(".onnx") && "decoder" in it }
        val joi = names.any { it.endsWith(".onnx") && "joiner" in it }
        val tok = names.any(::isTokens)
        return enc && dec && joi && tok
    }

    private fun isTokens(name: String): Boolean = name == "tokens.txt" || (name.startsWith("tokens") && !name.endsWith(".onnx") && !name.endsWith(".json"))

    private fun piperPair(names: List<String>): Boolean {
        val weights = names.filter { it.endsWith(".onnx") && !it.endsWith(".onnx.json") }.map { it.removeSuffix(".onnx") }
        val sidecars = names.filter { it.endsWith(".onnx.json") }.map { it.removeSuffix(".onnx.json") }
        return weights.any { it in sidecars }
    }

    private fun directories(files: List<String>): Map<String, List<String>> = files.groupBy { file ->
        val slash = file.lastIndexOf('/')
        if (slash < 0) "" else file.substring(0, slash).lowercase()
    }.mapValues { (_, grouped) -> grouped.map(::base) }

    private fun isGguf(name: String) = base(name).endsWith(".gguf")

    private fun isMmproj(name: String) = base(name).contains("mmproj")

    private fun base(name: String) = name.substringAfterLast('/').lowercase()
}

data class HubQuery(
    val pipelineTag: String? = null,
    val filters: List<String> = emptyList(),
    val search: String? = null,
)

data class HubModelRecord(
    val repoId: String,
    val pipelineTag: String = "",
    val tags: Set<String> = emptySet(),
    val architecture: String? = null,
    val files: List<String> = emptyList(),
    val fileSizes: Map<String, Long> = emptyMap(),
)

/** One downloadable file, or the closed set of files that file needs. */
data class DownloadChoice(
    val label: String,
    val paths: List<String>,
    val loads: Boolean,
    val note: String,
    val modality: String,
    val sizeBytes: Long = 0L,
)

data class FileMark(
    val path: String,
    val loads: Boolean,
    val note: String,
)
