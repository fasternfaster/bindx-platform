package org.bindx.runtime.engine

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EpContextModelTest {
    @Test
    fun matchingProfilePasses() {
        val declared = mapOf(
            "sample" to longArrayOf(1, 9, 64, 64),
            "timestep" to longArrayOf(1),
            "encoder_hidden_states" to longArrayOf(1, 77, 768),
        )
        assertNull(EpContextModel.checkProfile(declared, EpContextModel.SD15_INPAINT_UNET_512))
    }

    @Test
    fun wrongShapeFails() {
        val declared = mapOf("sample" to longArrayOf(1, 3, 768, 768))
        assertNotNull(EpContextModel.checkProfile(declared, EpContextModel.SD15_VAE_ENCODER_512))
    }

    @Test
    fun wrongNameFails() {
        val declared = mapOf("latent" to longArrayOf(1, 4, 64, 64))
        assertNotNull(EpContextModel.checkProfile(declared, EpContextModel.SD15_VAE_DECODER_512))
    }
}
