package org.bindx.chat.viewmodel

import android.app.Activity
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.client.BindXClient
import org.bindx.core.IBindXService
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks [readResidentModalities] before callers depend on the move.
 * A missing client, a bad code, a thrown failure, and a cancellation all clear both icon sets.
 */
class ResidentModalityRefreshTest {

    @Test
    fun aMissingClientClearsBothSets() = runBlocking {
        val read = readResidentModalities(null)
        assertEquals(emptySet<ParkingModality>(), read.residents)
        assertEquals(emptySet<ParkingModality>(), read.coupled)
    }

    @Test
    fun hubCodesBecomeResidentAndCoupledIcons() = runBlocking {
        val read = readResidentModalities(
            client {
                listOf(Modality.TEXT_LLM, Modality.TEXT_TO_IMAGE, "COUPLED:TEXT_LLM,VISION,VIDEO,STT,TTS")
            },
        )
        assertEquals(setOf(ParkingModality.TEXT, ParkingModality.IMAGE), read.residents)
        assertEquals(
            setOf(ParkingModality.TEXT, ParkingModality.VISION, ParkingModality.STT, ParkingModality.TTS),
            read.coupled,
        )
    }

    @Test
    fun anEmptyReadClearsBothSets() = runBlocking {
        val read = readResidentModalities(client { emptyList() })
        assertEquals(emptySet<ParkingModality>(), read.residents)
        assertEquals(emptySet<ParkingModality>(), read.coupled)
    }

    @Test
    fun anUnknownCodeClearsBothSets() = runBlocking {
        val read = readResidentModalities(client { listOf("HOLOGRAM") })
        assertEquals(emptySet<ParkingModality>(), read.residents)
        assertEquals(emptySet<ParkingModality>(), read.coupled)
    }

    @Test
    fun aServiceFailureClearsBothSets() = runBlocking {
        val read = readResidentModalities(client { throw IllegalStateException("down") })
        assertEquals(emptySet<ParkingModality>(), read.residents)
        assertEquals(emptySet<ParkingModality>(), read.coupled)
    }

    @Test
    fun aCancellationClearsBothSets() = runBlocking {
        val read = readResidentModalities(client { throw CancellationException("stopped") })
        assertEquals(emptySet<ParkingModality>(), read.residents)
        assertEquals(emptySet<ParkingModality>(), read.coupled)
    }

    @Test
    fun theReadRunsOnTheIoDispatcher() = runBlocking {
        var thread = ""
        readResidentModalities(
            client {
                thread = Thread.currentThread().name
                listOf(Modality.TEXT_LLM)
            },
        )
        assertTrue(thread.startsWith("DefaultDispatcher-worker"))
    }

    @Test
    fun failureLogNamesTheException() {
        assertEquals(
            "TEST_SPOKE_RESIDENCY_FAILED IllegalStateException: down",
            residencyFailureLog(IllegalStateException("down")),
        )
        assertEquals(
            "TEST_SPOKE_RESIDENCY_FAILED IllegalStateException: null",
            residencyFailureLog(IllegalStateException()),
        )
    }

    private fun client(read: () -> List<String>): BindXClient {
        val service = Proxy.newProxyInstance(
            IBindXService::class.java.classLoader,
            arrayOf(IBindXService::class.java),
        ) { _, method, _ ->
            if (method.name == "getResidentModalities") {
                read()
            } else {
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as IBindXService
        return BindXClient(Activity(), service)
    }
}
