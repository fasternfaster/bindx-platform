package org.bindx.runtime.service

import android.app.NotificationManager
import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.bindx.core.Modality
import org.bindx.runtime.security.AppAuthenticator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ConsentNotificationManagerBatchTest {

    private val context = mockk<Context>(relaxed = true)
    private lateinit var manager: ConsentNotificationManager

    @Before
    fun setUp() {
        manager = ConsentNotificationManager(context)
        manager.clearPendingModalities("com.test.spoke")
    }

    @Test
    fun `triggerConsentFlow records batch modalities immediately without debounce delay`() {
        val auth = AppAuthenticator.AuthResult.RequiresConsent(
            packageName = "com.test.spoke",
            certHash = "cert123",
            appName = "Test Spoke",
        )

        val batch = listOf(Modality.TEXT_LLM, Modality.VISION, Modality.TEXT_TO_IMAGE)
        manager.triggerConsentFlow(auth, batch)

        val pending = manager.getPendingModalities("com.test.spoke")
        // Assert modalities are recorded synchronously and immediately without 450ms debouncer
        assertEquals(3, pending.size)
        assertTrue(pending.contains(Modality.TEXT_LLM))
        assertTrue(pending.contains(Modality.VISION))
        assertTrue(pending.contains(Modality.TEXT_TO_IMAGE))

        // Subsequent single incremental trigger adds to pending immediately
        manager.triggerConsentFlow(auth, listOf(Modality.TTS))
        val updated = manager.getPendingModalities("com.test.spoke")
        assertEquals(4, updated.size)
        assertTrue(updated.contains(Modality.TTS))

        // Clear removes all pending modalities
        manager.clearPendingModalities("com.test.spoke")
        assertTrue(manager.getPendingModalities("com.test.spoke").isEmpty())
    }

    @Test
    fun `triggerConsentFlow launches ConsentActivity without posting a notification`() {
        val pkg = "com.test.consent.dialogonly"
        manager.clearPendingModalities(pkg)
        val notificationManager = mockk<NotificationManager>(relaxed = true)
        every { context.getSystemService(NotificationManager::class.java) } returns notificationManager

        val auth = AppAuthenticator.AuthResult.RequiresConsent(
            packageName = pkg,
            certHash = "cert456",
            appName = "Dialog Only App",
        )

        manager.triggerConsentFlow(auth, listOf(Modality.TEXT_LLM))

        verify(exactly = 1) { context.startActivity(any()) }
        verify(exactly = 0) { notificationManager.notify(any(), any()) }
        manager.clearPendingModalities(pkg)
    }
}
