package org.bindx.chat.audio

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug dump of one voice turn for offline barge/STT tuning.
 * See docs/VOICE_CAPTURE_HARNESS.md.
 */
object VoiceCapture {
    private const val TAG = "VoiceCapture"
    private const val PREFS = "voice_capture"
    private const val KEY_ENABLED = "voice_capture_enabled"
    private const val DIR = "voice_capture"

    private val enabled = AtomicBoolean(false)

    @Volatile private var turn: Turn? = null

    fun isEnabled(context: Context): Boolean {
        if (enabled.get()) return true
        val v =
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, false)
        enabled.set(v)
        return v
    }

    fun setEnabled(
        context: Context,
        on: Boolean,
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, on)
            .apply()
        enabled.set(on)
        Log.i(TAG, "enabled=$on dir=${rootDir(context).absolutePath}")
    }

    fun rootDir(context: Context): File {
        val base = context.applicationContext.getExternalFilesDir(null) ?: context.filesDir
        return File(base, DIR).also { it.mkdirs() }
    }

    @Synchronized
    fun beginTurn(
        context: Context,
        sessionId: String,
    ) {
        if (!isEnabled(context)) return
        flush(context)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeSession = sessionId.ifBlank { "nosession" }.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val n = (rootDir(context).listFiles()?.count { it.isDirectory } ?: 0) + 1
        val dir = File(rootDir(context), "${safeSession}_turn${n}_$stamp").also { it.mkdirs() }
        File(dir, "notes.txt").writeText(
            "What you intended to say (edit after pull):\n\n",
        )
        turn = Turn(dir, System.currentTimeMillis())
        event("turn_begin", mapOf("sessionId" to sessionId, "dir" to dir.absolutePath))
        Log.i(TAG, "turn begin ${dir.name}")
    }

    /** Begin a turn only if capture is on and no turn is already open (barge may have opened it). */
    @Synchronized
    fun ensureTurn(
        context: Context,
        sessionId: String,
    ) {
        if (!isEnabled(context)) return
        if (turn != null) return
        beginTurn(context, sessionId)
    }

    fun hasActiveTurn(): Boolean = turn != null

    fun event(
        name: String,
        extras: Map<String, Any?> = emptyMap(),
    ) {
        val t = turn ?: return
        val now = System.currentTimeMillis()
        val obj = JSONObject()
        obj.put("event", name)
        obj.put("epochMs", now)
        obj.put("tMs", now - t.t0)
        for ((k, v) in extras) {
            when (v) {
                null -> obj.put(k, JSONObject.NULL)
                is Number -> obj.put(k, v)
                is Boolean -> obj.put(k, v)
                else -> obj.put(k, v.toString())
            }
        }
        synchronized(t) { t.events.put(obj) }
    }

    fun writeWav(
        name: String,
        pcm16Le: ByteArray,
        sampleRate: Int = 16_000,
    ) {
        val t = turn ?: return
        if (pcm16Le.isEmpty()) return
        val f = File(t.dir, name)
        f.writeBytes(wrapWav(pcm16Le, sampleRate))
        event("wav_written", mapOf("file" to name, "pcmBytes" to pcm16Le.size))
    }

    fun appendLane4Pcm(pcm16Le: ByteArray) {
        val t = turn ?: return
        if (pcm16Le.isEmpty()) return
        synchronized(t) { t.lane4.write(pcm16Le) }
    }

    @Synchronized
    fun endTurn(
        context: Context,
        reason: String = "end",
    ) {
        val t = turn ?: return
        event("turn_end", mapOf("reason" to reason))
        val lane = synchronized(t) { t.lane4.toByteArray() }
        if (lane.isNotEmpty()) {
            File(t.dir, "lane4_sent.wav").writeBytes(wrapWav(lane, 16_000))
        }
        File(t.dir, "timeline.json").writeText(
            JSONObject()
                .put("t0EpochMs", t.t0)
                .put("events", t.events)
                .toString(2),
        )
        Log.i(TAG, "wrote ${t.dir.absolutePath} lane4Bytes=${lane.size}")
        turn = null
    }

    @Synchronized
    fun flush(context: Context) {
        if (turn != null) endTurn(context, "flush")
    }

    private data class Turn(
        val dir: File,
        val t0: Long,
        val events: JSONArray = JSONArray(),
        val lane4: ByteArrayOutputStream = ByteArrayOutputStream(),
    )

    private fun wrapWav(
        pcm: ByteArray,
        sampleRate: Int,
    ): ByteArray {
        val dataSize = pcm.size
        val out = ByteArray(44 + dataSize)

        fun putStr(
            o: Int,
            s: String,
        ) {
            for (i in s.indices) out[o + i] = s[i].code.toByte()
        }

        fun putInt(
            o: Int,
            v: Int,
        ) {
            out[o] = (v and 0xff).toByte()
            out[o + 1] = ((v shr 8) and 0xff).toByte()
            out[o + 2] = ((v shr 16) and 0xff).toByte()
            out[o + 3] = ((v shr 24) and 0xff).toByte()
        }

        fun putShort(
            o: Int,
            v: Int,
        ) {
            out[o] = (v and 0xff).toByte()
            out[o + 1] = ((v shr 8) and 0xff).toByte()
        }
        putStr(0, "RIFF")
        putInt(4, 36 + dataSize)
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, 1)
        putInt(24, sampleRate)
        putInt(28, sampleRate * 2)
        putShort(32, 2)
        putShort(34, 16)
        putStr(36, "data")
        putInt(40, dataSize)
        System.arraycopy(pcm, 0, out, 44, dataSize)
        return out
    }
}
