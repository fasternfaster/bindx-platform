package org.bindx.manager.ui.components.playground

import org.bindx.core.Modality
import org.bindx.manager.ui.model.PlaygroundModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkSkippedPersistTest {
    @Test
    fun skippedReasonSurvivesSaveAndLoad() {
        val c = BenchmarkCandidate(PlaygroundModel(id = "m", displayName = "m", modality = Modality.TTS, format = "ONNX"), isModelAvailable = false)
        val r = BenchmarkInstallCheck.skipResult(c, BenchmarkTask.TTS, emptySet(), null)!!
        val json = BenchmarkResultCodec.toSaved(c, r, BenchmarkTask.TTS).toJson()
        val back = BenchmarkResultCodec.toResult(c, SavedCandidateResultData.fromJson(json))
        assertEquals(BenchmarkInstallCheck.SKIPPED_NOT_INSTALLED, back.skippedReason)
        // Older saves have none.
        json.remove("skippedReason")
        assertNull(SavedCandidateResultData.fromJson(json).skippedReason)
    }
}
