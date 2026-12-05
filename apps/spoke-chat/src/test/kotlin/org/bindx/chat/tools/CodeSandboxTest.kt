package org.bindx.chat.tools

import java.io.File
import org.bindx.chat.sandbox.CodeSandboxHost
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeSandboxTest {
    @Test
    fun javascriptAndPythonDefaultOffAndNeedNoWorkspace() {
        assertFalse(SpokeToolSettings().runJavascript)
        assertFalse(SpokeToolSettings().runPython)
        assertFalse(SpokeTools.RUN_JAVASCRIPT.defaultEnabled)
        assertFalse(SpokeTools.RUN_JAVASCRIPT.leavesPhone)
        assertFalse(SpokeTools.RUN_JAVASCRIPT.needsWorkspace)
        assertFalse(SpokeTools.RUN_PYTHON.needsWorkspace)
        val offered = SpokeTools.offered(
            SpokeToolSettings(master = true, codeAccess = true, runJavascript = true, runPython = true, categoryCode = true),
            templateSupportsTools = true,
        ).map { it.functionName }
        assertEquals(
            listOf("clock", "search_chat", "run_javascript", "run_python"),
            offered,
        )
        assertEquals("Ran JavaScript", ToolRoundText.summary("run_javascript", """{"code":"1"}"""))
        assertEquals("Ran Python", ToolRoundText.summary("run_python", """{"code":"1"}"""))
    }

    @Test
    fun aLocalModelOffersOneCodeTool() {
        val both = SpokeToolSettings(master = true, codeAccess = true, runJavascript = true, runPython = true, categoryCode = true)
        val wide = names(both, contextTokens = 32_768)
        assertEquals(listOf("clock", "search_chat", "run_python"), wide)
        val javascript = names(both.copy(runPython = false), contextTokens = 32_768)
        assertEquals(listOf("clock", "calculator", "search_chat", "run_javascript"), javascript)
        val small = names(both, contextTokens = SpokeTools.SMALL_CONTEXT)
        assertEquals(listOf("clock", "calculator", "search_chat"), small)
        val smallJavascript = names(both.copy(runPython = false), contextTokens = SpokeTools.SMALL_CONTEXT)
        assertEquals(listOf("clock", "calculator", "search_chat", "run_javascript"), smallJavascript)

        val local = ModelOption(
            id = "local",
            name = "Local",
            modality = Modality.TEXT_LLM,
            tier = "",
            sizeText = "",
            note = "",
            format = "GGUF",
            contextWindow = 32_768,
        )
        assertEquals(
            wide,
            ToolSupport.toolsForTurn(local, both, resident = 1).map { it.functionName },
        )
        assertEquals(
            small,
            ToolSupport.toolsForTurn(local.copy(contextWindow = SpokeTools.SMALL_CONTEXT), both, resident = 1)
                .map { it.functionName },
        )
        val cloud = local.copy(isCloud = true, contextWindow = 8_192, canCallTools = true)
        assertEquals(
            listOf("clock", "search_chat", "run_javascript", "run_python"),
            ToolSupport.toolsForTurn(cloud, both, resident = 0).map { it.functionName },
        )
        assertTrue(both.runJavascript)
        assertTrue(both.runPython)
    }

    private fun names(settings: SpokeToolSettings, contextTokens: Int): List<String> =
        SpokeTools.offered(
            settings,
            templateSupportsTools = true,
            contextTokens = contextTokens,
            localModel = true,
        ).map { it.functionName }

    @Test
    fun aJobCarriesCopiedTextAndNoUri() {
        val job = CodeJob(
            CodeJob.JAVASCRIPT,
            "console.log(1)",
            listOf(ScratchFile("notes/a.txt", "hello")),
        )
        val encoded = JSONObject(job.encode())
        assertFalse(encoded.has("uri"))
        assertFalse(encoded.getJSONArray("files").getJSONObject(0).has("uri"))
        assertEquals("hello", encoded.getJSONArray("files").getJSONObject(0).getString("text"))
        assertNull(CodeJob.decode("""{"language":"javascript","code":"1","uri":"content://tree/x"}"""))
        assertNull(
            CodeJob.decode(
                """{"language":"javascript","code":"1","files":[{"path":"../secret","text":"a"}]}""",
            ),
        )
        assertNull(CodeJob.decode("""{"language":"ruby","code":"1"}"""))
    }

    @Test
    fun namedFilesStayInsideTheWorkspace() {
        assertEquals(
            "Error: ${WorkspaceTools.NO_FOLDER}",
            SpokeToolRunner.run("run_javascript", """{"code":"1","files":["a.txt"]}""").text,
        )
        val root = folder("workspace")
        file(root, "a.txt", "hello")
        val missing = CodeJobs.prepare(
            CodeJob.JAVASCRIPT,
            """{"code":"1","files":["missing.txt"]}""",
            root,
        )
        assertTrue(missing is PreparedCode.Failed)
        assertEquals("That file is not in the workspace.", (missing as PreparedCode.Failed).run.text)
        val jail = CodeJobs.prepare(
            CodeJob.JAVASCRIPT,
            """{"code":"1","files":["../secret"]}""",
            root,
        )
        assertEquals(WorkspaceTools.LEAVES, (jail as PreparedCode.Failed).run.text)
        val uri = CodeJobs.prepare(
            CodeJob.JAVASCRIPT,
            """{"code":"1","files":["content://tree/x"]}""",
            root,
        )
        assertEquals(WorkspaceTools.LEAVES, (uri as PreparedCode.Failed).run.text)
        root.subdir("notes")
        val folderPath = CodeJobs.prepare(
            CodeJob.PYTHON,
            """{"code":"print(1)","files":["notes"]}""",
            root,
        )
        assertEquals("That path is a folder.", (folderPath as PreparedCode.Failed).run.text)
        file(root, "bin.dat", "a\u0000b")
        val binary = CodeJobs.prepare(
            CodeJob.JAVASCRIPT,
            """{"code":"1","files":["bin.dat"]}""",
            root,
        )
        assertEquals("That file is not text.", (binary as PreparedCode.Failed).run.text)
        val long = "x".repeat(CodeLimits.FILE_CAP + 1)
        file(root, "long.txt", long)
        val cut = CodeJobs.prepare(
            CodeJob.JAVASCRIPT,
            """{"code":"1","files":["long.txt"]}""",
            root,
        )
        val ready = cut as PreparedCode.Ready
        assertEquals(CodeLimits.FILE_CAP, ready.job.files.single().text.length)
        assertEquals("long.txt was cut to ${CodeLimits.FILE_CAP} characters.", ready.notes.single())
        assertEquals("hello", (root.child("a.txt") as CodeMemory).text)
        val many = (1..9).joinToString(",") { "\"f$it.txt\"" }
        val tooMany = CodeJobs.prepare(
            CodeJob.JAVASCRIPT,
            """{"code":"1","files":[$many]}""",
            root,
        )
        assertEquals(
            "At most ${CodeLimits.MAX_FILES} files can be copied.",
            (tooMany as PreparedCode.Failed).run.text,
        )
        assertEquals(
            "Error: Say which program to run.",
            SpokeToolRunner.run("run_javascript", """{"code":"  "}""").text,
        )
    }

    @Test
    fun capsStopALongRun() {
        assertEquals(1234L, CodeLimits.rssKb("Name:\tfoo\nVmRSS:\t1234 kB\n"))
        assertNull(CodeLimits.rssKb("Name:\tfoo\n"))
        val live = CodeLimits.liveRssKb()
        if (File("/proc/self/status").isFile) {
            assertTrue(live != null && live > 0L)
        } else {
            assertNull(live)
        }
        assertFalse(CodeLimits.shouldStop(0, 1_000, 1_000))
        assertTrue(CodeLimits.shouldStop(CodeLimits.KILL_MS, 1_000, 1_000))
        assertFalse(CodeLimits.shouldStop(1_000, 1_000, 1_000L + CodeLimits.MEMORY_GROWTH_KB))
        assertTrue(CodeLimits.shouldStop(1_000, 1_000, 1_000L + CodeLimits.MEMORY_GROWTH_KB + 1))
        assertFalse(CodeLimits.shouldStop(1_000, null, 9_999_999))
    }

    @Test
    fun theInterpreterProcessIsIsolated() {
        val manifest = manifestText()
        assertTrue(manifest.contains("""android:name=".sandbox.CodeSandboxService""""))
        assertTrue(manifest.contains("""android:exported="false""""))
        assertTrue(manifest.contains("""android:isolatedProcess="true""""))
        assertTrue(manifest.contains("""android:process=":code_sandbox""""))
    }

    @Test
    fun hostRunsAProgramAfterTheInterpreterIsLoaded() {
        // Warm up HotSpot JIT + WASI runtime once so first-run JVM RSS growth on Linux CI
        // does not trip CodeLimits.MEMORY_GROWTH_KB during CodeSandboxHost.execute.
        CodeEngines.run(CodeJob(CodeJob.PYTHON, "pass", emptyList()))
        val python = CodeResult.decode(
            CodeSandboxHost.execute(CodeJob(CodeJob.PYTHON, "print(6*7)", emptyList()).encode()),
        )
        assertFalse(python.text, python.error)
        assertTrue(python.text.contains("42"))
        val javascript = CodeResult.decode(
            CodeSandboxHost.execute(
                CodeJob(CodeJob.JAVASCRIPT, "console.log(String(6*7))", emptyList()).encode(),
            ),
        )
        assertFalse(javascript.text, javascript.error)
        assertTrue(javascript.text.contains("42"))
    }

    @Test
    fun javascriptPrintsAndCannotFetchOrReadAFile() {
        val sum = CodeEngines.run(CodeJob(CodeJob.JAVASCRIPT, "console.log(String(6*7))", emptyList()))
        assertFalse(sum.error)
        assertTrue(sum.text.contains("42"))
        val quiet = CodeEngines.run(CodeJob(CodeJob.JAVASCRIPT, "var unused = 1", emptyList()))
        assertEquals(CodeLimits.EMPTY, quiet.text)
        assertFalse(quiet.error)
        val fetch = CodeEngines.run(
            CodeJob(
                CodeJob.JAVASCRIPT,
                """
                if (typeof fetch !== "undefined") console.log("HAS_FETCH");
                if (typeof require !== "undefined") console.log("HAS_REQUIRE");
                try { console.log(String(typeof std)); } catch (e) { console.log("NO_STD"); }
                console.log("CHECKED");
                """.trimIndent(),
                emptyList(),
            ),
        )
        assertFalse(fetch.text.contains("HAS_FETCH"))
        assertFalse(fetch.text.contains("HAS_REQUIRE"))
        assertTrue(fetch.text.contains("CHECKED"))
        val scratch = CodeEngines.run(
            CodeJob(CodeJob.JAVASCRIPT, "outputs[\"note.txt\"] = \"hello\"", emptyList()),
        )
        assertFalse(scratch.error)
        assertTrue(scratch.text.contains("Wrote note.txt:\nhello"))
        assertTrue(scratch.text.contains("Created outputs: [\"note.txt\" (5 chars)]"))
        val huge = CodeEngines.run(
            CodeJob(CodeJob.JAVASCRIPT, "console.log(\"x\".repeat(20000))", emptyList()),
        )
        assertTrue(huge.text.contains("Cut to ${CodeLimits.OUTPUT_CAP} characters."))
        assertTrue(huge.text.length < CodeLimits.OUTPUT_CAP + 80)
        val cap = ResultCaps.forWindow(8_192).textChars
        val shorter = CodeEngines.run(
            CodeJob(CodeJob.JAVASCRIPT, "console.log(\"x\".repeat(20000))", emptyList(), outputCap = cap),
        )
        assertTrue(shorter.text.contains("Cut to $cap characters."))
        assertTrue(shorter.text.length < cap + 80)
        val decoded = CodeJob.decode(CodeJob(CodeJob.JAVASCRIPT, "1", emptyList(), outputCap = cap).encode())
        assertEquals(cap, decoded!!.outputCap)
        val kept = CodeJob.decode("""{"language":"javascript","code":"1","outputCap":10}""")
        assertEquals(10, kept!!.outputCap)
        val ceiling = CodeJob.decode("""{"language":"javascript","code":"1","outputCap":99999}""")
        assertEquals(CodeLimits.OUTPUT_CAP, ceiling!!.outputCap)
    }

    @Test
    fun javascriptReadsCopiedTextAndDoesNotWriteTheWorkspace() {
        val root = folder("workspace")
        val note = file(root, "note.txt", "from-disk")
        val run = SpokeToolRunner.run(
            "run_javascript",
            """{"code":"console.log(inputs[\"note.txt\"]); outputs[\"note.txt\"] = \"changed\";","files":["note.txt"]}""",
            ToolTurnContext(workspace = root),
        )
        assertFalse(run.error)
        assertTrue(run.text.contains("from-disk"))
        assertTrue(run.text.contains("Wrote note.txt:\nchanged"))
        assertEquals("from-disk", note.text)
        val opened = CodeEngines.run(
            CodeJob(
                CodeJob.JAVASCRIPT,
                """
                var text = open("note.txt").read();
                console.log(text);
                open("out.txt", "w").write(text.toUpperCase());
                """.trimIndent(),
                listOf(ScratchFile("note.txt", "hello")),
            ),
        )
        assertFalse(opened.text, opened.error)
        assertTrue(opened.text.contains("hello"))
        assertTrue(opened.text.contains("Wrote out.txt:\nHELLO"))
    }

    @Test
    fun pythonPrintsAndCannotOpenASocketOrAHostFile() {
        val wasm = wasmBytes()
        assertEquals(0x00.toByte(), wasm[0])
        assertEquals(0x61.toByte(), wasm[1])
        assertEquals(0x73.toByte(), wasm[2])
        assertEquals(0x6D.toByte(), wasm[3])
        assertEquals(370_907, wasm.size)
        val sum = CodeEngines.run(CodeJob(CodeJob.PYTHON, "print(6*7)", emptyList()))
        assertFalse(sum.text, sum.error)
        assertTrue(sum.text.contains("42"))
        val open = CodeEngines.run(
            CodeJob(
                CodeJob.PYTHON,
                """
                try:
                    data = open("/etc/passwd").read()
                    print("OPENED")
                    print(data)
                except Exception:
                    print("OPEN_FAIL")
                """.trimIndent(),
                emptyList(),
            ),
        )
        assertFalse(open.text.contains("OPENED"))
        assertTrue(open.text.contains("OPEN_FAIL"))
        val socket = CodeEngines.run(
            CodeJob(
                CodeJob.PYTHON,
                """
                try:
                    import socket
                    s = socket.socket()
                    s.connect(("1.1.1.1", 80))
                    print("CONNECTED")
                except Exception:
                    print("SOCKET_FAIL")
                """.trimIndent(),
                emptyList(),
            ),
        )
        assertFalse(socket.text.contains("CONNECTED"))
        assertTrue(socket.text.contains("SOCKET_FAIL"))
        val host = CodeEngines.run(
            CodeJob(
                CodeJob.PYTHON,
                """
                try:
                    import os
                    print("OS_IMPORTED")
                    try:
                        print("LISTED " + str(os.listdir("/")))
                    except Exception:
                        print("LIST_FAIL")
                except Exception:
                    print("OS_MISSING")
                """.trimIndent(),
                emptyList(),
            ),
        )
        assertTrue(host.text.contains("OS_IMPORTED"))
        assertTrue(host.text.contains("LIST_FAIL"))
        val bridge = CodeEngines.run(
            CodeJob(
                CodeJob.PYTHON,
                """
                try:
                    import host
                    print(host.call("open", "/etc/passwd"))
                    print("HOST_OK")
                except Exception:
                    print("HOST_FAIL")
                """.trimIndent(),
                emptyList(),
            ),
        )
        assertFalse(bridge.text.contains("HOST_OK"))
        assertTrue(bridge.text.contains("HOST_FAIL"))
        val scratch = CodeEngines.run(
            CodeJob(CodeJob.PYTHON, "outputs[\"out.txt\"] = \"py\"", emptyList()),
        )
        assertFalse(scratch.error)
        assertTrue(scratch.text.contains("Wrote out.txt:\npy"))
        assertTrue(scratch.text.contains("Created outputs: [\"out.txt\" (2 chars)]"))
        val missingKey = CodeEngines.run(
            CodeJob(
                CodeJob.PYTHON,
                """
                try:
                    open("missing.txt")
                except Exception as e:
                    print(type(e).__name__)
                    print(e)
                """.trimIndent(),
                listOf(ScratchFile("note.txt", "hello")),
            ),
        )
        assertTrue(missingKey.text, missingKey.text.contains("KeyError"))
        assertTrue(missingKey.text.contains("Available: note.txt"))
        val opened = CodeEngines.run(
            CodeJob(
                CodeJob.PYTHON,
                """
                with open("note.txt") as handle:
                    text = handle.read()
                print(text)
                out = open("out.txt", "w")
                out.write(text.upper())
                """.trimIndent(),
                listOf(ScratchFile("note.txt", "hello")),
            ),
        )
        assertFalse(opened.text, opened.error)
        assertTrue(opened.text.contains("hello"))
        assertTrue(opened.text.contains("Wrote out.txt:\nHELLO"))
    }

    private fun manifestText(): String {
        val file = listOf(
            File("src/main/AndroidManifest.xml"),
            File("apps/spoke-chat/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile } ?: error("AndroidManifest.xml was not found")
        return file.readText()
    }

    private fun wasmBytes(): ByteArray {
        val fromClasspath = javaClass.classLoader?.getResourceAsStream("sandbox/micropython-wasi.wasm")
        if (fromClasspath != null) return fromClasspath.use { it.readBytes() }
        val file = listOf(
            File("src/main/resources/sandbox/micropython-wasi.wasm"),
            File("apps/spoke-chat/src/main/resources/sandbox/micropython-wasi.wasm"),
        ).firstOrNull { it.isFile } ?: error("micropython-wasi.wasm was not found")
        return file.readBytes()
    }

    private fun folder(name: String): CodeMemory = CodeMemory(name, true)

    private fun CodeMemory.subdir(name: String): CodeMemory =
        CodeMemory(name, true).also { add(it) }

    private fun file(parent: CodeMemory, name: String, text: String): CodeMemory {
        val file = CodeMemory(name, false, text)
        parent.add(file)
        return file
    }
}

private class CodeMemory(
    override val name: String,
    override val isDirectory: Boolean,
    var text: String = "",
) : WorkspaceEntry {
    private val kids = mutableListOf<CodeMemory>()

    fun add(child: CodeMemory) {
        kids.add(child)
    }

    override fun children(): List<WorkspaceEntry> = kids.toList()

    override fun child(name: String): WorkspaceEntry? = kids.firstOrNull { it.name == name }

    override fun byteLength(): Long = if (isDirectory) 0L else text.toByteArray(Charsets.UTF_8).size.toLong()

    override fun readBytes(maxBytes: Int): ByteArray {
        val all = text.toByteArray(Charsets.UTF_8)
        return if (all.size <= maxBytes) all else all.copyOf(maxBytes)
    }

    override fun writeText(text: String): Boolean {
        if (isDirectory) return false
        this.text = text
        return true
    }

    override fun addFile(name: String): WorkspaceEntry? {
        if (!isDirectory || child(name) != null) return null
        return CodeMemory(name, false).also { kids.add(it) }
    }

    override fun addDirectory(name: String): WorkspaceEntry? {
        if (!isDirectory || child(name) != null) return null
        return CodeMemory(name, true).also { kids.add(it) }
    }
}
