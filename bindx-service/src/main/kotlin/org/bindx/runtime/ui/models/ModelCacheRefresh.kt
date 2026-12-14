package org.bindx.runtime.ui.models

import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal const val LITERT_CACHE_DIR = "litert_cache"
internal const val TENSORFOLD_SAF_DIR = "tensorfold_saf"

/** Bits match [FileObserver]. Kept here so JVM tests do not read the Android stub. */
internal const val CACHE_EVENT_MODIFY = 0x00000002
internal const val CACHE_EVENT_CLOSE_WRITE = 0x00000008
internal const val CACHE_EVENT_MOVED_FROM = 0x00000040
internal const val CACHE_EVENT_MOVED_TO = 0x00000080
internal const val CACHE_EVENT_CREATE = 0x00000100
internal const val CACHE_EVENT_DELETE = 0x00000200
internal const val CACHE_EVENT_DELETE_SELF = 0x00000400
internal const val CACHE_EVENT_MOVE_SELF = 0x00000800

internal const val CACHE_MUTATION_MASK =
    CACHE_EVENT_MODIFY or
        CACHE_EVENT_CLOSE_WRITE or
        CACHE_EVENT_MOVED_FROM or
        CACHE_EVENT_MOVED_TO or
        CACHE_EVENT_CREATE or
        CACHE_EVENT_DELETE or
        CACHE_EVENT_DELETE_SELF or
        CACHE_EVENT_MOVE_SELF

private const val CACHE_REFRESH_DEBOUNCE_MS = 200L

internal data class ModelCacheWatchSet(
    val cacheDirs: List<File>,
    val parentDirs: List<File>,
)

/** `litert_cache` + `tensorfold_saf` plus the cache and files roots [org.bindx.runtime.storage.LiteRtModelCache] scans. */
internal fun modelCacheWatchSet(cacheDir: File?, filesDir: File?): ModelCacheWatchSet {
    val parents = listOfNotNull(cacheDir, filesDir).distinctBy { it.path }
    val tfRoot = cacheDir?.let { File(it, TENSORFOLD_SAF_DIR) }
    val tfModelDirs = tfRoot?.takeIf { it.isDirectory }?.listFiles()?.filter { it.isDirectory }.orEmpty()
    val caches = parents.map { File(it, LITERT_CACHE_DIR) } + listOfNotNull(tfRoot) + tfModelDirs
    return ModelCacheWatchSet(caches, parents)
}

/**
 * Changes when a file that the model-card cache total can see is added, removed, or rewritten.
 * Files inside other subdirectories, such as `tts_audio/`, do not move the stamp.
 */
internal fun modelCacheDirectoryStamp(cacheDirs: List<File>, parentDirs: List<File>): Long {
    var stamp = 17L
    for (dir in cacheDirs) {
        stamp = stamp * 31 + directoryFileStamp(dir)
    }
    for (dir in parentDirs) {
        stamp = stamp * 31 + directoryFileStamp(dir)
    }
    return stamp
}

private fun directoryFileStamp(dir: File): Long {
    if (!dir.isDirectory) return 1L
    val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    var stamp = 3L
    stamp = stamp * 31 + files.size
    for (file in files) {
        stamp = stamp * 31 + file.name.hashCode()
        stamp = stamp * 31 + file.length()
        stamp = stamp xor file.lastModified()
    }
    return stamp
}

/** Decides when a card should read the cache size again. */
internal class ModelCacheRevision {
    var value: Int = 0
        private set

    private var stamp = 0L
    private var primed = false

    fun prime(cacheDirs: List<File>, parentDirs: List<File>) = synchronized(this) {
        stamp = modelCacheDirectoryStamp(cacheDirs, parentDirs)
        primed = true
    }

    fun onResume(cacheDirs: List<File>, parentDirs: List<File>) = synchronized(this) {
        stamp = modelCacheDirectoryStamp(cacheDirs, parentDirs)
        value += 1
    }

    fun onDirectoryEvent(cacheDirs: List<File>, parentDirs: List<File>, event: Int): Boolean = synchronized(this) {
        if (event and CACHE_MUTATION_MASK == 0) return false
        val next = modelCacheDirectoryStamp(cacheDirs, parentDirs)
        if (primed && next == stamp) return false
        stamp = next
        primed = true
        value += 1
        true
    }
}

/**
 * One watch for the Models tab. [FileObserver] does not see files inside a child directory,
 * so `litert_cache` has its own observer once that directory exists.
 */
internal class ModelCacheDirectoryWatch(
    private val cacheDir: File?,
    private val filesDir: File?,
    private val onChanged: () -> Unit,
) {
    private val revision = ModelCacheRevision()
    private val handler = Handler(Looper.getMainLooper())
    private val observers = mutableListOf<FileObserver>()
    private val watched = mutableSetOf<String>()
    private val deliver = Runnable { onChanged() }

    fun start() {
        val set = modelCacheWatchSet(cacheDir, filesDir)
        revision.prime(set.cacheDirs, set.parentDirs)
        arm()
    }

    fun onResume() {
        val set = modelCacheWatchSet(cacheDir, filesDir)
        revision.onResume(set.cacheDirs, set.parentDirs)
        arm()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onChanged()
        } else {
            handler.post { onChanged() }
        }
    }

    fun stop() {
        handler.removeCallbacks(deliver)
        observers.forEach { it.stopWatching() }
        observers.clear()
        watched.clear()
    }

    private fun arm() {
        val set = modelCacheWatchSet(cacheDir, filesDir)
        set.cacheDirs.filter { it.isDirectory }.forEach { watch(it) }
        set.parentDirs.filter { it.isDirectory }.forEach { watch(it) }
    }

    @Suppress("DEPRECATION") // FileObserver(File) is API 29. minSdk is 27.
    private fun watch(dir: File) {
        if (!watched.add(dir.absolutePath)) return
        val observer = object : FileObserver(dir.absolutePath, CACHE_MUTATION_MASK) {
            override fun onEvent(event: Int, path: String?) {
                val set = modelCacheWatchSet(cacheDir, filesDir)
                val changed = revision.onDirectoryEvent(set.cacheDirs, set.parentDirs, event)
                if (path == LITERT_CACHE_DIR || path == TENSORFOLD_SAF_DIR) handler.post { arm() }
                if (!changed) return
                handler.removeCallbacks(deliver)
                handler.postDelayed(deliver, CACHE_REFRESH_DEBOUNCE_MS)
            }
        }
        observer.startWatching()
        observers.add(observer)
    }
}

private val inAppCacheMutationVersion = MutableStateFlow(0)

/** Notifies all active [rememberModelCacheRevision] observers immediately after an in-app cache clear. */
internal fun notifyModelCacheChanged() {
    inAppCacheMutationVersion.update { it + 1 }
}

internal fun currentInAppCacheMutationVersion(): Int = inAppCacheMutationVersion.value

/** Bumps when the activity resumes, a watched cache directory changes, or an in-app cache operation runs. */
@Composable
fun rememberModelCacheRevision(): Int {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var revision by remember { mutableStateOf(0) }
    val inAppVersion by inAppCacheMutationVersion.asStateFlow().collectAsState()
    DisposableEffect(lifecycleOwner, context) {
        val watch = ModelCacheDirectoryWatch(context.cacheDir, context.filesDir) { revision += 1 }
        watch.start()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) watch.onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            watch.stop()
        }
    }
    return revision + inAppVersion
}
