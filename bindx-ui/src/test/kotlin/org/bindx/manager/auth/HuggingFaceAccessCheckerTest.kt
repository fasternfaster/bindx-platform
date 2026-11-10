package org.bindx.manager.auth

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HuggingFaceAccessCheckerTest {

    @Test
    fun httpCodeMapsToTheDetailsButton() {
        assertEquals(ModelAccessStatus.AUTH_REQUIRED, statusForHttpCode(401))
        assertEquals(ModelAccessStatus.LICENSE_REQUIRED, statusForHttpCode(403))
        assertEquals(ModelAccessStatus.GRANTED, statusForHttpCode(200))
        assertEquals(ModelAccessStatus.GRANTED, statusForHttpCode(302))
    }

    @Test
    fun blankUrlDoesNotAskTheNetwork() = runBlocking {
        assertEquals(ModelAccessStatus.GRANTED, HuggingFaceAccessChecker.checkAccess("", null))
        assertEquals(ModelAccessStatus.GRANTED, HuggingFaceAccessChecker.checkAccess("#frag", "hf_token"))
    }
}
