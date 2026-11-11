package org.bindx.manager.marketplace

import org.json.JSONArray
import org.json.JSONObject

/** One file in a Hub repository tree. */
data class RepoFile(
    val path: String,
    val sizeBytes: Long = 0L,
)

/**
 * One downloadable package inferred from a repository file list.
 * [primary] is the first weight file. [companions] are the other shards,
 * the paired projector, and the tokenizer files that belong with it.
 */
data class PlannedPackage(
    val label: String,
    val format: String,
    val primary: String,
    val companions: List<String> = emptyList(),
    val confident: Boolean = true,
) {
    val paths: List<String> get() = listOf(primary) + companions
}

/**
 * Groups a Hugging Face file tree into packages without reading the model card.
 * A GGUF quant is one file, or every shard of a split. Safetensors, PyTorch,
 * AWQ, and GPTQ follow the index `weight_map` when it is supplied, otherwise
 * the shard names. A subfolder with its own weights is its own package.
 */
internal object PackageManifest {
    private val QUANT = Regex("(iq[1-4]_[a-z0-9]+|q[2-8]_(?:k_[a-z0-9]+|[0-9k]+)|bf16|f16|f32)")
    private val GGUF_SHARD = Regex("""^(?<base>.+)-(?<part>\d{5})-of-(?<total>\d{5})\.gguf$""", RegexOption.IGNORE_CASE)
    private val GGUF_PART = Regex("""^(?<base>.+)\.gguf\.part(?<part>\d+)of(?<total>\d+)$""", RegexOption.IGNORE_CASE)
    private val GGUF_SPLIT = Regex("""^(?<base>.+)\.gguf-split-(?<part>[a-z])$""", RegexOption.IGNORE_CASE)
    private val TENSOR_SHARD = Regex("""^(?<base>.+)-(?<part>\d{5})-of-(?<total>\d{5})\.safetensors$""", RegexOption.IGNORE_CASE)
    private val PYTORCH_SHARD = Regex("""^pytorch_model-(?<part>\d{5})-of-(?<total>\d{5})\.bin$""", RegexOption.IGNORE_CASE)

    private val METADATA = setOf(
        "config.json",
        "generation_config.json",
        "tokenizer.json",
        "tokenizer_config.json",
        "tokenizer.model",
        "vocab.json",
        "merges.txt",
        "special_tokens_map.json",
        "chat_template.jinja",
        "preprocessor_config.json",
        "video_preprocessor_config.json",
        "processor_config.json",
        "quant_config.json",
        "added_tokens.json",
    )

    fun plan(files: List<RepoFile>, weightMaps: Map<String, List<String>> = emptyMap()): List<PlannedPackage> {
        val byDir = files.groupBy { parent(it.path) }
        val packs = mutableListOf<PlannedPackage>()
        for ((dir, dirFiles) in byDir) {
            packs += ggufPackages(dir, dirFiles)
            packs += tensorPackage(dir, dirFiles, weightMaps)
        }
        return disambiguate(packs)
    }

    /** Every GGUF, including sidecars, as one file or one split. The RAM bound reads the first shard. */
    fun ggufGroups(files: List<RepoFile>): List<List<String>> {
        return files.groupBy { parent(it.path) }.values.flatMap { dirFiles ->
            val gguf = dirFiles.filter { isGgufName(leaf(it.path)) }
            groupGguf(gguf).map { it.paths }
        }
    }

    /** Files from a Hub tree response, including files whose size is zero. */
    fun parseTree(json: String): List<RepoFile> {
        val array = JSONArray(json)
        val files = mutableListOf<RepoFile>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optString("type") != "file") continue
            val path = obj.optString("path")
            if (path.isEmpty()) continue
            files += RepoFile(path, obj.optLong("size", 0L))
        }
        return files
    }

    /** Filenames named by a safetensors or PyTorch `weight_map`. */
    fun parseWeightMap(json: String): List<String> {
        val map = JSONObject(json).optJSONObject("weight_map") ?: return emptyList()
        val names = linkedSetOf<String>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val file = map.optString(keys.next())
            if (file.isNotEmpty()) names += file
        }
        return names.toList()
    }

    private fun ggufPackages(dir: String, dirFiles: List<RepoFile>): List<PlannedPackage> {
        val gguf = dirFiles.filter { isGgufName(leaf(it.path)) }
        val projectors = gguf.filter { "mmproj" in leaf(it.path) }
        val weights = gguf.filter { !HubSearch.isSidecarGguf(it.path) }
        val groups = groupGguf(weights)
        if (groups.isEmpty()) return emptyList()
        val projectorGroups = groupGguf(projectors)
        return groups.map { group ->
            val paired = pairedProjectorPaths(group.label, projectorGroups.flatMap { it.paths })
            packageOf(folderLabel(dir, group.label), "GGUF", group, paired)
        }
    }

    /**
     * The projector files for one weight. A matching quant wins. Otherwise one projector with no
     * quant token, otherwise the only projector. F16, then BF16, then F32, is the shared projector
     * when every named quant belongs to a different weight.
     */
    fun pairedProjectorPaths(weightName: String, projectorPaths: List<String>): List<String> {
        if (projectorPaths.isEmpty()) return emptyList()
        val token = quantToken(weightName)
        if (token != null) {
            val matched = projectorPaths.filter { quantToken(it) == token }
            if (matched.isNotEmpty()) return matched
        }
        val plain = projectorPaths.filter { quantToken(it) == null }
        if (plain.size == 1) return plain
        if (projectorPaths.size == 1) return projectorPaths
        for (precision in FULL_PRECISION) {
            val found = projectorPaths.filter { quantToken(it) == precision }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun tensorPackage(
        dir: String,
        dirFiles: List<RepoFile>,
        weightMaps: Map<String, List<String>>,
    ): List<PlannedPackage> {
        val known = dirFiles.map { it.path }.toSet()
        val index = dirFiles.firstOrNull { isIndex(leaf(it.path)) }
        if (index != null) {
            val mapped = weightMaps[index.path].orEmpty()
            val weights = if (mapped.isNotEmpty()) {
                mapped.map { locate(known, index.path, it) }
            } else {
                shardPaths(dirFiles)
            }.ifEmpty {
                dirFiles.map { it.path }.filter { isSingleTensor(leaf(it)) }
            }
            if (weights.isNotEmpty()) {
                val complete = mapped.isNotEmpty() || shardsComplete(weights) || weights.size == 1 && isSingleTensor(leaf(weights.first()))
                return listOf(tensorPack(dir, index.path, weights, dirFiles, complete))
            }
        }

        val shardGroups = looseTensorGroups(dirFiles)
        if (shardGroups.isNotEmpty()) {
            return shardGroups.map { (base, paths) ->
                val label = if (base.equals("model", true) || base.equals("pytorch_model", true)) "Safetensors" else base
                tensorPack(dir, null, paths, dirFiles, shardsComplete(paths), label)
            }
        }

        val measurePath = dirFiles.firstOrNull { leaf(it.path) == "measurement.json" }?.path
        val tensors = dirFiles.filter { leaf(it.path).endsWith(".safetensors") }.map { it.path }
        if (measurePath != null && tensors.isNotEmpty()) {
            val extras = (metadata(dirFiles) + measurePath).distinct()
            return listOf(
                PlannedPackage(
                    label = folderLabel(dir, "EXL2"),
                    format = "EXL2",
                    primary = tensors.first(),
                    companions = (tensors.drop(1) + extras).distinct().filter { it != tensors.first() },
                    confident = true,
                ),
            )
        }

        val single = dirFiles.firstOrNull { isSingleTensor(leaf(it.path)) }
        if (single != null) {
            return listOf(tensorPack(dir, null, listOf(single.path), dirFiles, true))
        }

        if (dir.isNotEmpty() && dirFiles.any { leaf(it.path) == "config.json" }) {
            val extra = dirFiles.filter { isLooseWeight(leaf(it.path)) && !leaf(it.path).endsWith(".gguf") }
            if (extra.isNotEmpty()) {
                return listOf(tensorPack(dir, null, extra.map { it.path }, dirFiles, true))
            }
        }
        return emptyList()
    }

    private fun tensorPack(
        dir: String,
        indexPath: String?,
        weights: List<String>,
        dirFiles: List<RepoFile>,
        confident: Boolean,
        label: String = "Safetensors",
    ): PlannedPackage {
        val primary = weights.first()
        val companions = (weights.drop(1) + metadata(dirFiles) + listOfNotNull(indexPath))
            .distinct()
            .filter { it != primary }
        return PlannedPackage(
            label = folderLabel(dir, label),
            format = "Safetensors",
            primary = primary,
            companions = companions,
            confident = confident,
        )
    }

    private fun packageOf(label: String, format: String, group: ShardGroup, extra: List<String> = emptyList()): PlannedPackage {
        val paths = group.paths
        return PlannedPackage(
            label = label,
            format = format,
            primary = paths.first(),
            companions = (paths.drop(1) + extra).distinct(),
            confident = group.confident,
        )
    }

    private fun groupGguf(files: List<RepoFile>): List<ShardGroup> {
        val groups = linkedMapOf<String, ShardAcc>()
        for (file in files) {
            val display = file.path.substringAfterLast('/')
            val name = display.lowercase()
            val shard = GGUF_SHARD.matchEntire(name)
            val part = GGUF_PART.matchEntire(name)
            val split = GGUF_SPLIT.matchEntire(name)
            val (key, base, index, total) = when {
                shard != null -> Quad(
                    shard.named("base").lowercase(),
                    shard.named("base"),
                    shard.named("part").toInt(),
                    shard.named("total").toInt(),
                )
                part != null -> Quad(
                    part.named("base").lowercase(),
                    part.named("base"),
                    part.named("part").toInt(),
                    part.named("total").toInt(),
                )
                split != null -> {
                    val letter = split.named("part").first().code - 'a'.code + 1
                    Quad(split.named("base").lowercase(), split.named("base"), letter, null)
                }
                else -> Quad(file.path.lowercase(), display, 1, 1)
            }
            val acc = groups.getOrPut(key) { ShardAcc(base, total) }
            acc.parts += index to file.path
            if (total != null && acc.total != null && acc.total != total) acc.totalMismatch = true
            if (total == null) acc.total = null
        }
        return groups.values.map { it.toGroup() }
    }

    private fun looseTensorGroups(dirFiles: List<RepoFile>): List<Pair<String, List<String>>> {
        val groups = linkedMapOf<String, MutableList<Pair<Int, String>>>()
        for (file in dirFiles) {
            val name = leaf(file.path)
            val tensor = TENSOR_SHARD.matchEntire(name)
            val torch = PYTORCH_SHARD.matchEntire(name)
            val (base, index) = when {
                tensor != null -> tensor.named("base") to tensor.named("part").toInt()
                torch != null -> "pytorch_model" to torch.named("part").toInt()
                else -> continue
            }
            groups.getOrPut(base) { mutableListOf() }.add(index to file.path)
        }
        return groups.map { (base, parts) -> base to parts.sortedBy { it.first }.map { it.second } }
    }

    private fun shardPaths(dirFiles: List<RepoFile>): List<String> =
        looseTensorGroups(dirFiles).flatMap { it.second }

    private fun shardsComplete(paths: List<String>): Boolean {
        if (paths.isEmpty()) return false
        val totals = paths.mapNotNull { path ->
            val name = leaf(path)
            TENSOR_SHARD.matchEntire(name)?.named("total")?.toInt()
                ?: PYTORCH_SHARD.matchEntire(name)?.named("total")?.toInt()
        }
        if (totals.isEmpty()) return paths.size == 1
        val total = totals.first()
        if (totals.any { it != total } || paths.size != total) return false
        val parts = paths.mapNotNull { path ->
            val name = leaf(path)
            TENSOR_SHARD.matchEntire(name)?.named("part")?.toInt()
                ?: PYTORCH_SHARD.matchEntire(name)?.named("part")?.toInt()
        }.toSet()
        return parts == (1..total).toSet()
    }

    private fun metadata(dirFiles: List<RepoFile>): List<String> =
        dirFiles.map { it.path }.filter { path ->
            val name = leaf(path)
            name in METADATA || name.endsWith(".jinja")
        }.sorted()

    private fun locate(known: Set<String>, indexPath: String, name: String): String {
        if (name in known) return name
        val dir = parent(indexPath)
        val joined = if (dir.isEmpty()) name else "$dir/$name"
        return if (joined in known) joined else joined
    }

    private fun disambiguate(packs: List<PlannedPackage>): List<PlannedPackage> {
        val counts = packs.groupingBy { it.label }.eachCount()
        val seen = mutableMapOf<String, Int>()
        return packs.map { pack ->
            if (counts[pack.label] == 1) {
                pack
            } else {
                val n = (seen[pack.label] ?: 0) + 1
                seen[pack.label] = n
                pack.copy(label = "${pack.label} $n")
            }
        }
    }

    private fun folderLabel(dir: String, label: String): String {
        if (dir.isEmpty()) return label
        return dir.substringAfterLast('/') + " / " + label
    }

    private fun quantToken(label: String): String? = QUANT.find(label.lowercase())?.value?.uppercase()

    private val FULL_PRECISION = listOf("F16", "BF16", "F32")

    private fun isIndex(name: String): Boolean =
        name == "model.safetensors.index.json" || name == "pytorch_model.bin.index.json"

    private fun isSingleTensor(name: String): Boolean =
        name == "model.safetensors" || name == "pytorch_model.bin"

    private fun isLooseWeight(name: String): Boolean =
        name.endsWith(".safetensors") || name.endsWith(".bin") || name.endsWith(".gguf")

    private fun parent(path: String): String {
        val slash = path.lastIndexOf('/')
        return if (slash < 0) "" else path.substring(0, slash)
    }

    private fun isGgufName(name: String): Boolean =
        name.endsWith(".gguf") || ".gguf.part" in name || ".gguf-split-" in name

    private fun leaf(path: String) = path.substringAfterLast('/').lowercase()

    private fun MatchResult.named(name: String): String = groups[name]?.value.orEmpty()

    private data class Quad(val key: String, val base: String, val index: Int, val total: Int?)

    private class ShardAcc(val base: String, var total: Int?) {
        val parts = mutableListOf<Pair<Int, String>>()
        var totalMismatch = false

        fun toGroup(): ShardGroup {
            val ordered = parts.sortedBy { it.first }.map { it.second }
            val token = QUANT.find(base.lowercase())?.value?.uppercase()
            val label = token ?: ordered.first().substringAfterLast('/')
            val expected = total
            val have = parts.map { it.first }.toSet()
            val confident = !totalMismatch && expected != null && have == (1..expected).toSet()
            return ShardGroup(label, ordered, confident)
        }
    }

    private data class ShardGroup(val label: String, val paths: List<String>, val confident: Boolean)
}
