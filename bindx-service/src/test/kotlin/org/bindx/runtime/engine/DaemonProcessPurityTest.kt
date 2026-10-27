package org.bindx.runtime.engine

import java.io.File
import java.util.jar.JarFile
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.service.AudioStreamHandler
import org.bindx.runtime.service.BindXService
import org.bindx.runtime.service.ImageInferencePath
import org.bindx.runtime.service.SttInferencePath
import org.bindx.runtime.service.TestControlAudioProbes
import org.bindx.runtime.service.TestControlInferenceProbe
import org.bindx.runtime.service.TestControlIpcHarness
import org.bindx.runtime.service.TestControlReceiver
import org.bindx.runtime.service.TextInferencePath
import org.bindx.runtime.service.TtsInferencePath
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonProcessPurityTest {
    @Test
    fun daemonTypesDoNotReferenceNativeEngines() {
        val types = listOf(
            BindXService::class.java,
            TextInferencePath::class.java,
            ImageInferencePath::class.java,
            TtsInferencePath::class.java,
            SttInferencePath::class.java,
            AudioStreamHandler::class.java,
            BindXApplication::class.java,
            LifecycleManager::class.java,
            Class.forName("org.bindx.runtime.service.InferenceMemoryStaging"),
            Class.forName("org.bindx.runtime.ui.statuschrome.HubModelChromeSnapshotKt"),
            TestControlAudioProbes::class.java,
            TestControlInferenceProbe::class.java,
            TestControlIpcHarness::class.java,
            TestControlReceiver::class.java,
        )
        val forbidden = listOf(
            "org/bindx/runtime/engine/SherpaSttEngine",
            "org/bindx/runtime/engine/WhisperEngine",
            "org/bindx/runtime/engine/PiperTtsEngine",
            "org/bindx/runtime/engine/OnnxEngine",
            "org/bindx/runtime/engine/QnnEngine",
            "org/bindx/runtime/engine/StableDiffusionEngine",
            "org/bindx/runtime/engine/LlamaEngine",
        )
        val offenders = mutableListOf<String>()
        for (type in types) {
            for ((name, bytes) in classBytes(type)) {
                val text = String(bytes, Charsets.ISO_8859_1)
                for (engine in forbidden) {
                    if (text.contains(engine)) offenders += "$name -> $engine"
                }
            }
        }
        assertTrue(offenders.joinToString("\n"), offenders.isEmpty())
    }

    private fun classBytes(type: Class<*>): List<Pair<String, ByteArray>> {
        val resource = type.name.replace('.', '/') + ".class"
        val url = type.classLoader?.getResource(resource) ?: error("missing $resource")
        val own = url.openStream().use { it.readBytes() }
        val siblings = when (url.protocol) {
            "file" -> {
                val file = File(url.toURI())
                val prefix = file.name.removeSuffix(".class") + "$"
                file.parentFile?.listFiles()
                    ?.filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".class") }
                    ?.map { it.name to it.readBytes() }
                    .orEmpty()
            }

            "jar" -> {
                val jarPath = url.path.substringAfter("file:").substringBefore("!")
                val prefix = resource.removeSuffix(".class") + "$"
                JarFile(File(java.net.URLDecoder.decode(jarPath, "UTF-8"))).use { jar ->
                    jar.entries().asSequence()
                        .filter { !it.isDirectory && it.name.startsWith(prefix) && it.name.endsWith(".class") }
                        .map { entry -> entry.name to jar.getInputStream(entry).use { it.readBytes() } }
                        .toList()
                }
            }

            else -> emptyList()
        }
        return listOf(type.name to own) + siblings
    }
}
