package org.bindx.manager.ui.components.playground

/**
 * Text for the matrix's "About results" info dialog: one short bullet per visible column that needs one,
 * so the matrix itself carries no explanation text.
 */
object BenchmarkAboutResults {
    private const val B = "\u2022 "

    fun text(columnIds: Set<String>, tasks: Set<BenchmarkTask>): String {
        val lines = mutableListOf("${B}Tap a column header to sort. Columns shows or hides them.")
        if ("rtf" in columnIds) {
            lines += "${B}RTF = processing time \u00F7 audio length. Lower is better; below 1.0 is faster than real time. " +
                "Model load and prompt read are excluded (Total Time has them). n/a = not reported."
            if (BenchmarkTask.STT in tasks) {
                lines += "${B}The Android platform recognizer is fed each clip in real time (no mic), so its RTF is about 1.0 by design. Compare it on WER."
            }
        }
        if ("ttfa" in columnIds) {
            val names = listOfNotNull(
                "1st Audio".takeIf { BenchmarkTask.TTS in tasks },
                "1st Token".takeIf { BenchmarkTask.STT in tasks },
            ).ifEmpty { listOf("1st Out") }
            lines += "${B}${names.joinToString(" / ")} = time to the first output."
        }
        if ("wer" in columnIds) lines += "${B}WER = word errors \u00F7 words in the expected transcript. Lower is better."
        if ("steps" in columnIds) lines += "${B}Steps = denoising steps the model ran. Each model can use a different count."
        if ("step1" in columnIds) lines += "${B}1st Step = time until the first denoising step. Lower is better."
        if ("stepss" in columnIds) lines += "${B}Steps/s = denoising steps per second of generation time. Model load is in Total Time."
        if (columnIds.any { it.startsWith("ttft") }) lines += "${B}TTFT = time until the first token. Lower is better."
        if (columnIds.any { it.startsWith("prefill") || it.startsWith("gen") }) lines += "${B}Prefill / Gen t/s = prompt read and generation speed in tokens per second."
        if ("tpsdrop" in columnIds) lines += "${B}TPS drop = last \u00F7 first token-speed slice of a turn. Below 0.75\u00D7 is flagged."
        if ("accel" in columnIds) lines += "${B}Accel = the hardware the model actually ran on."
        if ("peakram" in columnIds) lines += "${B}Peak RAM = highest memory use of the runtime during the run."
        if ("dtemp" in columnIds) lines += "${B}\u0394Temp = SoC temperature rise during the run."
        if ("thermal" in columnIds) {
            lines += "${B}Thermal = hottest Android thermal status in the run. Throttled means the phone slowed itself, so speeds are lower. " +
                "A second line, when present, is the hottest thermal headroom: 0 is cool, 1.0 is severe throttling."
        }
        if ("eval" in columnIds) lines += "${B}Eval = PASS when the final answer matches the expected answer."
        return lines.joinToString("\n")
    }
}
