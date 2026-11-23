package org.bindx.runtime.cloud

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.bindx.core.IBindXService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudGatewayBridgeTest {
    @Test
    fun stalledBindTimesOutReleasesLockAndUnbinds() = runBlocking {
        val context = mockk<Context>(relaxed = true)
        every { context.bindService(any(), any(), any<Int>()) } returns true
        val bridge = CloudGatewayBridge(context, bindTimeoutMs = 50L)

        val models = bridge.fetchCloudModels()
        assertTrue(models.isEmpty())
        verify(exactly = 1) { context.unbindService(any()) }

        // A second call must not deadlock on bindMutex.
        val second = bridge.getService()
        assertNull(second)
        verify(exactly = 2) { context.unbindService(any()) }
    }

    @Test
    fun onBindingDiedResumesImmediatelyAndAllowsRetry() = runBlocking {
        val context = mockk<Context>(relaxed = true)
        var calls = 0
        val binder = mockk<IBinder>(relaxed = true)
        every { binder.isBinderAlive } returns true
        every { binder.queryLocalInterface(any()) } returns mockk<IBindXService>(relaxed = true)

        every { context.bindService(any(), any(), any<Int>()) } answers {
            val conn = secondArg<ServiceConnection>()
            calls++
            if (calls == 1) {
                conn.onBindingDied(ComponentName("org.bindx.manager", "CloudGatewayService"))
            } else {
                conn.onServiceConnected(ComponentName("org.bindx.manager", "CloudGatewayService"), binder)
            }
            true
        }

        val bridge = CloudGatewayBridge(context, bindTimeoutMs = 5_000L)
        assertNull(bridge.getService())
        assertEquals(1, calls)

        val recovered = bridge.getService()
        assertNotNull(recovered)
        assertEquals(2, calls)
    }
}
