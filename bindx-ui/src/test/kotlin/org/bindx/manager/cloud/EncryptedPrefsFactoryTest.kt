package org.bindx.manager.cloud

import android.content.Context
import android.content.SharedPreferences
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import javax.crypto.AEADBadTagException

class EncryptedPrefsFactoryTest {
    private val context: Context = mockk(relaxed = true)
    private val recoveredPrefs: SharedPreferences = mockk(relaxed = true)

    @Test
    fun `recovers by deleting corrupted prefs on AEADBadTagException`() {
        var attempts = 0
        var deletedPrefs = 0
        var deletedMasterKey = 0

        val result =
            EncryptedPrefsFactory.createOrRecover(
                context = context,
                fileName = "bindx_vault",
                createFn = { _, _ ->
                    attempts++
                    if (attempts == 1) {
                        throw AEADBadTagException("Signature/MAC verification failed")
                    }
                    recoveredPrefs
                },
                deletePrefsFn = { _, _ -> deletedPrefs++ },
                deleteMasterKeyFn = { deletedMasterKey++ },
            )

        assertSame(recoveredPrefs, result)
        assertEquals(2, attempts)
        assertEquals(1, deletedPrefs)
        assertEquals(0, deletedMasterKey)
    }

    @Test
    fun `deletes master key and retries when prefs delete alone fails`() {
        var attempts = 0
        var deletedPrefs = 0
        var deletedMasterKey = 0

        val result =
            EncryptedPrefsFactory.createOrRecover(
                context = context,
                fileName = "bindx_vault",
                createFn = { _, _ ->
                    attempts++
                    if (attempts <= 2) {
                        throw AEADBadTagException("Signature/MAC verification failed")
                    }
                    recoveredPrefs
                },
                deletePrefsFn = { _, _ -> deletedPrefs++ },
                deleteMasterKeyFn = { deletedMasterKey++ },
            )

        assertSame(recoveredPrefs, result)
        assertEquals(3, attempts)
        assertEquals(2, deletedPrefs)
        assertEquals(1, deletedMasterKey)
    }
}
