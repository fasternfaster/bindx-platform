package org.bindx.chat.ui.components

import org.bindx.chat.tools.ApiScopeToggle
import org.junit.Assert.assertEquals
import org.junit.Test

class EffectiveToolsSettingsTest {
    @Test
    fun resolveEffectiveToolStateReflectsScopeAndGates() {
        assertEquals(
            EffectiveToolState.INACTIVE_OFF,
            resolveEffectiveToolState(ApiScopeToggle.OFF, localModel = false, gateActive = true, toolsSupported = true),
        )
        assertEquals(
            EffectiveToolState.INACTIVE_API_ONLY,
            resolveEffectiveToolState(ApiScopeToggle.API, localModel = true, gateActive = true, toolsSupported = true),
        )
        assertEquals(
            EffectiveToolState.ACTIVE,
            resolveEffectiveToolState(ApiScopeToggle.API, localModel = false, gateActive = true, toolsSupported = true),
        )
        assertEquals(
            EffectiveToolState.ACTIVE,
            resolveEffectiveToolState(ApiScopeToggle.ON, localModel = true, gateActive = true, toolsSupported = true),
        )
        assertEquals(
            EffectiveToolState.INACTIVE_GATED,
            resolveEffectiveToolState(ApiScopeToggle.ON, localModel = false, gateActive = false, toolsSupported = true),
        )
        assertEquals(
            EffectiveToolState.INACTIVE_GATED,
            resolveEffectiveToolState(ApiScopeToggle.ON, localModel = false, gateActive = true, toolsSupported = false),
        )
    }
}
