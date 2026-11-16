package org.bindx.chat.viewmodel

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.chat.ui.statuschrome.parkingCoupled
import org.bindx.chat.ui.statuschrome.parkingResidents
import org.bindx.chat.ui.statuschrome.parkingWebApi
import org.bindx.client.BindXClient

internal data class ResidentModalityRead(
    val residents: Set<ParkingModality>,
    val coupled: Set<ParkingModality>,
    val webApi: Set<ParkingModality> = emptySet(),
)

internal fun residencyFailureLog(error: Exception): String = "TEST_SPOKE_RESIDENCY_FAILED ${error.javaClass.simpleName}: ${error.message}"

/**
 * Reads Hub worker residency. A failed read is logged and shows no icons: an unknown
 * residency is never drawn as loaded.
 */
internal suspend fun readResidentModalities(client: BindXClient?): ResidentModalityRead {
    if (client == null) {
        return ResidentModalityRead(emptySet(), emptySet(), emptySet())
    }
    return try {
        val codes = withContext(Dispatchers.IO) { client.getResidentModalities() }
        ResidentModalityRead(parkingResidents(codes), parkingCoupled(codes), parkingWebApi(codes))
    } catch (e: Exception) {
        Log.e("SpokeChat", residencyFailureLog(e))
        ResidentModalityRead(emptySet(), emptySet(), emptySet())
    }
}
