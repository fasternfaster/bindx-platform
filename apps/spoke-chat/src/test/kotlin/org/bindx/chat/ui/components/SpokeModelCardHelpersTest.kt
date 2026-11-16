package org.bindx.chat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokeModelCardHelpersTest {
    @Test
    fun resolveTierLevelOrdersKnownTiers() {
        assertEquals(1, resolveTierLevel("nano"))
        assertEquals(2, resolveTierLevel("small"))
        assertEquals(3, resolveTierLevel("medium"))
        assertEquals(4, resolveTierLevel("large"))
        assertEquals(2, resolveTierLevel("unknown"))
    }

    @Test
    fun mapFormatToIconIsStableForGguf() {
        val icon = mapFormatToIcon("gguf")
        assertEquals(mapFormatToIcon("GGUF"), icon)
    }

    @Test
    fun multimodalBadgeIsWhiteAndListsEveryModality() {
        val omni = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "TEXT_LLM", modalitiesCsv = "TEXT_LLM,VISION,VIDEO,STT,TTS")
        org.junit.Assert.assertEquals("Multimodal" to SpokeMultimodalColor, resolveSpokeModalityBadge(omni))
        org.junit.Assert.assertEquals(listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"), spokeModalityTags(omni))
        val audio = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "TEXT_LLM", modalitiesCsv = "TEXT_LLM,STT,TTS")
        org.junit.Assert.assertEquals("Multimodal", resolveSpokeModalityBadge(audio).first)
        val catalogAudio = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "MULTIMODAL", modalitiesCsv = "TEXT_LLM,STT,TTS")
        org.junit.Assert.assertEquals(listOf("TEXT_LLM", "STT", "TTS"), spokeModalityTags(catalogAudio))
        val text = ModelOption(id = "m", name = "m", tier = "T1", sizeText = "1 GB", modality = "TEXT_LLM", modalitiesCsv = "TEXT_LLM")
        org.junit.Assert.assertEquals("Text Gen", resolveSpokeModalityBadge(text).first)
    }

    @Test
    fun inactiveModalityIconsAreGreyedWhenSlotIsActive() {
        val naturalVisionColor = androidx.compose.ui.graphics.Color(0xFF8B5CF6)
        val naturalTextColor = androidx.compose.ui.graphics.Color(0xFFF59E0B)

        // When activeModality is null, icon retains its natural color
        assertEquals(naturalVisionColor, resolveSpokeTagIconColor("VISION", naturalVisionColor, null))
        assertEquals(naturalTextColor, resolveSpokeTagIconColor("TEXT_LLM", naturalTextColor, null))

        // When activeModality is VISION, VISION and VIDEO remain vibrant; TEXT, STT, TTS are greyed out
        assertEquals(naturalVisionColor, resolveSpokeTagIconColor("VISION", naturalVisionColor, org.bindx.chat.ui.statuschrome.ParkingModality.VISION))
        assertEquals(naturalVisionColor, resolveSpokeTagIconColor("VIDEO", naturalVisionColor, org.bindx.chat.ui.statuschrome.ParkingModality.VISION))
        assertEquals(SpokeInactiveModalityColor, resolveSpokeTagIconColor("TEXT_LLM", naturalTextColor, org.bindx.chat.ui.statuschrome.ParkingModality.VISION))
        assertEquals(SpokeInactiveModalityColor, resolveSpokeTagIconColor("STT", androidx.compose.ui.graphics.Color.Blue, org.bindx.chat.ui.statuschrome.ParkingModality.VISION))

        // When activeModality is TEXT, TEXT_LLM is vibrant, others are greyed out
        assertEquals(naturalTextColor, resolveSpokeTagIconColor("TEXT_LLM", naturalTextColor, org.bindx.chat.ui.statuschrome.ParkingModality.TEXT))
        assertEquals(SpokeInactiveModalityColor, resolveSpokeTagIconColor("VISION", naturalVisionColor, org.bindx.chat.ui.statuschrome.ParkingModality.TEXT))
    }

    @Test
    fun multipleActiveModalitiesRemainVibrant() {
        val naturalVisionColor = androidx.compose.ui.graphics.Color(0xFF8B5CF6)
        val naturalTextColor = androidx.compose.ui.graphics.Color(0xFFF59E0B)
        val naturalTtsColor = androidx.compose.ui.graphics.Color(0xFF10B981)

        val active = setOf(
            org.bindx.chat.ui.statuschrome.ParkingModality.TEXT,
            org.bindx.chat.ui.statuschrome.ParkingModality.VISION,
        )

        // TEXT_LLM and VISION are in active set -> vibrant
        assertEquals(naturalTextColor, resolveSpokeTagIconColor("TEXT_LLM", naturalTextColor, null, active))
        assertEquals(naturalVisionColor, resolveSpokeTagIconColor("VISION", naturalVisionColor, null, active))

        // TTS is NOT in active set -> greyed out
        assertEquals(SpokeInactiveModalityColor, resolveSpokeTagIconColor("TTS", naturalTtsColor, null, active))
    }

    @Test
    fun resolveSpokeCloudBadgeReturnsBlueForAvailableAndRedCrossForInaccessible() {
        val availableCloud = ModelOption(
            id = "gpt-4o",
            name = "GPT-4o",
            modality = "TEXT_LLM",
            tier = "LARGE",
            sizeText = "",
            isCloud = true,
            isAvailable = true,
            classificationError = null,
        )
        val (text1, color1) = resolveSpokeCloudBadge(availableCloud)
        assertEquals("☁️ API", text1)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF80D8FF), color1)

        val disconnectedCloud = ModelOption(
            id = "unsloth-model",
            name = "LFM3-Omni-2B",
            modality = "TEXT_LLM",
            tier = "LARGE",
            sizeText = "",
            isCloud = true,
            isAvailable = false,
            classificationError = "Connection timeout",
        )
        val (text2, color2) = resolveSpokeCloudBadge(disconnectedCloud)
        assertEquals("☁️❌ API", text2)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFF5252), color2)

        val errorCloud = ModelOption(
            id = "unsloth-model-2",
            name = "LFM3-Omni-2B",
            modality = "TEXT_LLM",
            tier = "LARGE",
            sizeText = "",
            isCloud = true,
            isAvailable = true,
            classificationError = "API key not configured",
        )
        val (text3, color3) = resolveSpokeCloudBadge(errorCloud)
        assertEquals("☁️❌ API", text3)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFF5252), color3)

        val checkingCloud = ModelOption(
            id = "checking-model",
            name = "LFM3-Omni-2B",
            modality = "TEXT_LLM",
            tier = "LARGE",
            sizeText = "",
            isCloud = true,
            isAvailable = false,
            classificationError = "Connectivity check in progress",
        )
        val (text4, color4) = resolveSpokeCloudBadge(checkingCloud)
        assertEquals("☁️⏳ API", text4)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFFB74D), color4)
    }
}
