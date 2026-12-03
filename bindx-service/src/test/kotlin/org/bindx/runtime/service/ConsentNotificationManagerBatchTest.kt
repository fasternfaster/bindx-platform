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
        manager.dismissConsentNotification("com.test.spoke")
        ConsentNotificationManager.clearSessionModalities("com.test.spoke")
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
        manager.dismissConsentNotification(pkg)
    }

    @Test
    fun `triggerConsentFlow throttles duplicate modalities but relaunches when a new modality joins`() {
        val pkg = "com.test.consent.coalesce"
        manager.dismissConsentNotification(pkg)
        val auth = AppAuthenticator.AuthResult.RequiresConsent(
            packageName = pkg,
            certHash = "cert789",
            appName = "Coalesce App",
        )

        manager.triggerConsentFlow(auth, listOf(Modality.TEXT_LLM))
        // Duplicate trigger for the same modality within guard window should be throttled.
        manager.triggerConsentFlow(auth, listOf(Modality.TEXT_LLM))
        verify(exactly = 1) { context.startActivity(any()) }

        // Adding new modalities within the guard window should deliver onNewIntent with the full set.
        manager.triggerConsentFlow(auth, listOf(Modality.VISION, Modality.TTS))
        verify(exactly = 2) { context.startActivity(any()) }
        assertEquals(listOf(Modality.TEXT_LLM, Modality.TTS, Modality.VISION), manager.getPendingModalities(pkg))

        manager.dismissConsentNotification(pkg)
    }

    @Test
    fun `rememberSessionModalities survives dismissConsentNotification and clearPendingModalities`() {
        val pkg = "com.test.consent.session"
        manager.dismissConsentNotification(pkg)
        ConsentNotificationManager.clearSessionModalities(pkg)

        manager.rememberSessionModalities(
            pkg,
            listOf(Modality.TEXT_LLM, Modality.VISION, Modality.TEXT_TO_IMAGE, Modality.TTS, Modality.STT),
        )
        manager.dismissConsentNotification(pkg)
        manager.clearPendingModalities(pkg)

        assertEquals(
            listOf(Modality.TEXT_LLM, Modality.VISION, Modality.TEXT_TO_IMAGE, Modality.TTS, Modality.STT),
            manager.getSessionModalities(pkg),
        )
        ConsentNotificationManager.clearSessionModalities(pkg)
    }
}
