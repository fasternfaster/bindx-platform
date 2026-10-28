package org.bindx.runtime.security

import android.content.Context
import android.content.pm.PackageManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.bindx.core.BindXError
import org.bindx.runtime.data.db.AppDatabase
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.AuthorizedAppDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppAuthenticatorTest {
    private val mockContext = mockk<Context>(relaxed = true)
    private val mockDb = mockk<AppDatabase>(relaxed = true)
    private val mockDao = mockk<AuthorizedAppDao>(relaxed = true)
    private val mockPm = mockk<PackageManager>(relaxed = true)

    private lateinit var authenticator: AppAuthenticator

    @Before
    fun setup() {
        every { mockContext.packageManager } returns mockPm
        every { mockDb.authorizedAppDao() } returns mockDao
        authenticator = AppAuthenticator(mockContext, mockDb)
    }

    @Test
    fun `isThrottled returns true when tokens exceed quota`() {
        val app =
            AuthorizedApp(
                packageName = "com.test.app",
                certHash = "12345",
                appName = "Test App",
                allowedModalities = "TEXT_LLM",
                dailyTokenQuota = 1000,
                tokensUsedToday = 1500,
                lastResetTimestamp = System.currentTimeMillis(),
            )
        assertTrue(app.isThrottled())
    }

    @Test
    fun `isThrottled returns false when dailyTokenQuota is zero`() {
        val app =
            AuthorizedApp(
                packageName = "com.test.app",
                certHash = "12345",
                appName = "Test App",
                allowedModalities = "TEXT_LLM",
                dailyTokenQuota = 0,
                tokensUsedToday = 150000,
                lastResetTimestamp = System.currentTimeMillis(),
            )
        assertFalse(app.isThrottled())
    }

    @Test
    fun `isThrottled returns false for first party bindx apps`() {
        val app =
            AuthorizedApp(
                packageName = "org.bindx.chat",
                certHash = "12345",
                appName = "Spoke Chat",
                allowedModalities = "TEXT_LLM",
                dailyTokenQuota = 1000,
                tokensUsedToday = 150000,
                lastResetTimestamp = System.currentTimeMillis(),
            )
        assertFalse(app.isThrottled())
    }

    @Test
    fun `isExpired returns true when expiresAt has passed`() {
        val app =
            AuthorizedApp(
                packageName = "com.test.app",
                certHash = "12345",
                appName = "Test App",
                allowedModalities = "TEXT_LLM",
                expiresAt = System.currentTimeMillis() - 10000L,
            )
        assertTrue(app.isExpired())
    }
}
