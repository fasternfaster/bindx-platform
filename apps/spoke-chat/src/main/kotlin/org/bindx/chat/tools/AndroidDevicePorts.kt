package org.bindx.chat.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Foreground clipboard. A read shows the system paste notice on Android 12 and later. */
internal class AndroidClipboard(private val context: Context) : ClipboardPort {
    override fun read(): ClipboardRead = onMain {
        val manager = manager() ?: return@onMain ClipboardRead.Unavailable
        val clip = runCatching { manager.primaryClip }.getOrNull() ?: return@onMain ClipboardRead.Empty
        if (clip.itemCount == 0) return@onMain ClipboardRead.Empty
        val item = clip.getItemAt(0)
        val text = item.text?.toString()?.takeIf { it.isNotBlank() }
            ?: item.htmlText?.takeIf { it.isNotBlank() }
        if (text.isNullOrBlank()) ClipboardRead.NotText else ClipboardRead.Text(text)
    } ?: ClipboardRead.Unavailable

    override fun write(text: String): Boolean = onMain {
        val manager = manager() ?: return@onMain false
        runCatching {
            manager.setPrimaryClip(ClipData.newPlainText("Spoke Chat", text))
            true
        }.getOrDefault(false)
    } ?: false

    private fun manager(): ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
}

/**
 * Device location through [LocationManager]. A coarse call never reads GPS.
 * A fine call uses GPS when precise permission is granted, and the network fix otherwise.
 * [current] waits off the main thread.
 */
internal class AndroidLocation(private val context: Context) : LocationPort {
    override fun access(fine: Boolean): LocationAccess {
        val precise = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val approximate = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!precise && !approximate) return LocationAccess.DENIED
        if (fine && !precise) return LocationAccess.COARSE_ONLY
        return LocationAccess.GRANTED
    }

    @SuppressLint("MissingPermission")
    override fun current(fine: Boolean, cancelled: () -> Boolean): LocationFix? {
        if (access(fine) == LocationAccess.DENIED) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        if (fine && granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            val gps = read(manager, LocationManager.GPS_PROVIDER, cancelled)
            if (gps != null) return toFix(gps, coarse = false)
            if (cancelled()) return null
        }
        val network = read(manager, LocationManager.NETWORK_PROVIDER, cancelled)
            ?: last(manager, LocationManager.NETWORK_PROVIDER)
            ?: last(manager, LocationManager.PASSIVE_PROVIDER)
        return network?.let { LocationTool.coarsen(toFix(it, coarse = true)) }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun read(manager: LocationManager, provider: String, cancelled: () -> Boolean): Location? {
        if (!enabled(manager, provider) || cancelled()) return null
        val fresh = if (Build.VERSION.SDK_INT >= 30) {
            awaitCurrent(manager, provider, cancelled)
        } else {
            awaitLegacy(manager, provider, cancelled)
        }
        return fresh ?: last(manager, provider)
    }

    @SuppressLint("MissingPermission")
    private fun last(manager: LocationManager, provider: String): Location? =
        runCatching { manager.getLastKnownLocation(provider) }.getOrNull()

    private fun awaitCurrent(manager: LocationManager, provider: String, cancelled: () -> Boolean): Location? {
        val signal = CancellationSignal()
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<Location>(1)
        val started = runCatching {
            manager.getCurrentLocation(provider, signal, executor) { location ->
                holder[0] = location
                latch.countDown()
            }
            true
        }.getOrDefault(false)
        if (!started) return null
        waitFor(latch, signal, cancelled)
        return holder[0]
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun awaitLegacy(manager: LocationManager, provider: String, cancelled: () -> Boolean): Location? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<Location>(1)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                holder[0] = location
                latch.countDown()
            }

            @Deprecated("Legacy provider callback.")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit

            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) {
                latch.countDown()
            }
        }
        val started = runCatching {
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            true
        }.getOrDefault(false)
        if (!started) return null
        try {
            waitFor(latch, signal = null, cancelled)
        } finally {
            runCatching { manager.removeUpdates(listener) }
        }
        return holder[0]
    }

    private fun waitFor(latch: CountDownLatch, signal: CancellationSignal?, cancelled: () -> Boolean) {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) {
                signal?.cancel()
                return
            }
            if (latch.await(200, TimeUnit.MILLISECONDS)) return
        }
        signal?.cancel()
    }

    private fun toFix(location: Location, coarse: Boolean): LocationFix = LocationFix(
        latitude = location.latitude,
        longitude = location.longitude,
        accuracyMeters = if (location.hasAccuracy()) location.accuracy else 0f,
        epochMs = location.time,
        coarse = coarse,
    )

    private fun enabled(manager: LocationManager, provider: String): Boolean =
        runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)

    private companion object {
        const val WAIT_MS = 12_000L
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "spoke-location").apply { isDaemon = true }
        }
    }
}

private fun <T> onMain(block: () -> T): T? {
    if (Looper.myLooper() == Looper.getMainLooper()) return block()
    val latch = CountDownLatch(1)
    val holder = arrayOfNulls<Any>(1)
    var failed = false
    Handler(Looper.getMainLooper()).post {
        try {
            holder[0] = block()
        } catch (_: Throwable) {
            failed = true
        } finally {
            latch.countDown()
        }
    }
    if (!latch.await(2, TimeUnit.SECONDS) || failed) return null
    @Suppress("UNCHECKED_CAST")
    return holder[0] as T
}
