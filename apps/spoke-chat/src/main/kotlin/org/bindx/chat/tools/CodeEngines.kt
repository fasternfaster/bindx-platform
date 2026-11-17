package org.bindx.chat.tools

import io.roastedroot.quickjs4j.core.Engine
import io.roastedroot.quickjs4j.core.Runner
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.json.JSONObject
import run.endive.log.BasicLogger
import run.endive.runtime.ExecutionCompletedException
import run.endive.runtime.HostFunction
import run.endive.runtime.ImportValues
import run.endive.runtime.Instance
import run.endive.wasm.Parser
import run.endive.wasm.WasmModule
import run.endive.wasm.types.FunctionType
import run.endive.wasm.types.ValType
import run.endive.wasi.WasiExitException
import run.endive.wasi.WasiOptions
import run.endive.wasi.WasiPreview1

/** Runs one program. The caller has already copied the scratch files. */
internal interface CodeSandbox {
    fun run(job: CodeJob): CodeResult
}

internal data class CodeResult(val text: String, val error: Boolean) {
    fun encode(): String = JSONObject().put("text", text).put("error", error).toString()

    companion object {
        fun decode(raw: String): CodeResult {
            val obj = runCatching { JSONObject(raw) }.getOrNull()
                ?: return CodeResult(CodeLimits.UNAVAILABLE, error = true)
            return CodeResult(obj.optString("text"), obj.optBoolean("error"))
        }
    }
}

/**
 * QuickJS and MicroPython. Neither is given a host directory or a socket.
 * QuickJS is the quickjs4j build, which has no filesystem module.
 * MicroPython is a WASI module. Socket calls are not implemented, and no directory is mounted.
 * Its `host.call` import returns failure, so that bridge cannot leave the process.
 */
internal object CodeEngines : CodeSandbox {
    private const val MARK = "\n__BINDX_END__\n"

    private val pythonModule: WasmModule by lazy {
        val bytes = wasmBytes()
        Parser.parse(bytes)
    }

    /**
     * Loads MicroPython. The sandbox calls this before it records resident memory,
     * so the parse is not counted as the program's growth.
     */
    fun loadInterpreter(language: String) {
        if (language == CodeJob.PYTHON) loadPythonModule()
    }

    private fun loadPythonModule(): WasmModule = pythonModule

    override fun run(job: CodeJob): CodeResult {
        val result = when (job.language) {
            CodeJob.JAVASCRIPT -> javascript(job)
            CodeJob.PYTHON -> python(job)
            else -> CodeResult("Unknown language.", error = true)
        }
        return result
    }

    private fun javascript(job: CodeJob): CodeResult {
        return try {
            // Android has no System.getLogger. The default engine logger calls it and the process dies.
            val engine = Engine.builder().withLogger(BasicLogger()).build()
            Runner.builder()
                .withEngine(engine)
                .withTimeoutMs(CodeLimits.TIMEOUT_MS)
                .withCompilationTimeoutMs(CodeLimits.TIMEOUT_MS)
                .build()
                .use { runner ->
                    runner.compileAndExec(jsProgram(job))
                    finish(runner.stdout(), runner.stderr())
                }
        } catch (e: RuntimeException) {
            val message = e.message.orEmpty()
            if (message.startsWith("Timeout")) {
                return CodeResult(CodeLimits.TIMED_OUT, error = true)
            }
            val stdout = message.substringAfter("stdout:", "")
            if (stdout.contains(MARK)) return finish(stdout, "")
            val stderr = message.substringAfter("stderr:", "").substringBefore("\nstdout:").trim()
            if (stderr.isNotEmpty()) return CodeResult(CodeLimits.cap(stderr), error = true)
            CodeResult("The program could not be compiled.", error = true)
        }
    }

    private fun python(job: CodeJob): CodeResult {
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val options = WasiOptions.builder()
            .withStdout(stdout)
            .withStderr(stderr)
            .withArguments(listOf("micropython", "-c", pythonProgram(job)))
            .withThrowOnExit0(false)
            .build()
        val wasi = WasiPreview1.builder().withOptions(options).build()
        val imports = ImportValues.builder()
        for (function in wasi.toHostFunctions()) {
            imports.addFunction(function)
        }
        imports.addFunction(hostResultCap)
        imports.addFunction(hostCallDenied)
        try {
            Instance.builder(pythonModule)
                .withImportValues(imports.build())
                .build()
                .close()
            return finish(stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8))
        } catch (_: ExecutionCompletedException) {
            return finish(stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8))
        } catch (e: WasiExitException) {
            val err = stderr.toString(StandardCharsets.UTF_8).trim()
            val out = stdout.toString(StandardCharsets.UTF_8)
            if (out.contains(MARK)) return finish(out, err)
            return CodeResult(CodeLimits.cap(err.ifBlank { e.message ?: "The program stopped." }), error = true)
        } catch (e: Exception) {
            val err = stderr.toString(StandardCharsets.UTF_8).trim()
            val detail = err.ifBlank { e.message?.lineSequence()?.firstOrNull().orEmpty() }
            return CodeResult(CodeLimits.cap(detail.ifBlank { "The program could not be run." }), error = true)
        } finally {
            wasi.close()
        }
    }

    private fun jsProgram(job: CodeJob): String = buildString {
        append("var inputs = ").append(filesJson(job)).append(";\n")
        append("var outputs = {};\n")
        append("var __error = \"\";\n")
        append("try {\n")
        append(job.code).append('\n')
        append("} catch (e) {\n")
        append("  __error = String(e);\n")
        append("}\n")
        append("console.log(\"\\n__BINDX_END__\\n\" + JSON.stringify({error: __error, outputs: outputs}));\n")
    }

    private fun pythonProgram(job: CodeJob): String {
        val payload = JSONObject()
            .put("code", job.code)
            .put("files", JSONObject(filesJson(job)))
        val quoted = JSONObject.quote(payload.toString())
        return """
            import json
            __job = json.loads($quoted)
            inputs = __job["files"]
            outputs = {}
            __error = ""
            try:
                exec(__job["code"])
            except Exception as e:
                __error = str(e)
            __out = {}
            for __k in outputs:
                __out[str(__k)] = str(outputs[__k])
            print("\n__BINDX_END__\n" + json.dumps({"error": __error, "outputs": __out}))
            """.trimIndent()
    }

    private fun filesJson(job: CodeJob): String {
        val obj = JSONObject()
        job.files.forEach { file -> obj.put(file.path, file.text) }
        return obj.toString()
    }

    private fun finish(stdout: String, stderr: String): CodeResult {
        val mark = stdout.lastIndexOf(MARK)
        if (mark < 0) {
            val err = stderr.trim()
            val out = CodeLimits.cap(stdout.trim())
            if (err.isNotEmpty() && out.isEmpty()) return CodeResult(CodeLimits.cap(err), error = true)
            if (out.isEmpty()) return CodeResult(CodeLimits.EMPTY, error = false)
            return CodeResult(out, error = false)
        }
        val printed = stdout.substring(0, mark).trim()
        val payload = stdout.substring(mark + MARK.length).trim()
        val obj = runCatching { JSONObject(payload) }.getOrNull()
        val error = obj?.optString("error").orEmpty().trim()
        val written = readOutputs(obj?.optJSONObject("outputs"))
        return present(printed, error, written)
    }

    private fun readOutputs(obj: JSONObject?): List<ScratchFile> {
        if (obj == null) return emptyList()
        val files = ArrayList<ScratchFile>()
        val keys = obj.keys()
        while (keys.hasNext() && files.size < CodeLimits.MAX_FILES) {
            val key = keys.next()
            if (WorkspacePaths.segments(key).isNullOrEmpty()) continue
            val value = obj.opt(key) ?: continue
            val text = if (value is String) value else value.toString()
            if (text.length > CodeLimits.FILE_CAP || text.contains('\u0000')) continue
            files.add(ScratchFile(key, text))
        }
        return files
    }

    private fun present(printed: String, error: String, written: List<ScratchFile>): CodeResult {
        val body = StringBuilder()
        if (printed.isNotEmpty()) body.append(printed)
        written.forEach { file ->
            if (body.isNotEmpty()) body.append("\n\n")
            body.append("Wrote ${file.path}:\n${file.text}")
        }
        if (error.isNotEmpty()) {
            val shown = if (body.isEmpty()) error else error + "\n\n" + body
            return CodeResult(CodeLimits.cap(shown), error = true)
        }
        val text = body.toString().ifBlank { CodeLimits.EMPTY }
        return CodeResult(CodeLimits.cap(text), error = false)
    }

    /**
     * The vendored module asks the host how large a callback result may be.
     * Zero tells it to use its own default. Nothing is copied out.
     */
    private val hostResultCap = HostFunction(
        "micropython_wasm",
        "host_result_cap",
        FunctionType.returning(ValType.I32),
    ) { _, _ -> longArrayOf(0) }

    /** The guest `host` module. A denied call cannot read files or open a socket. */
    private val hostCallDenied = HostFunction(
        "micropython_wasm",
        "host_call",
        FunctionType.of(
            arrayOf(ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32),
            arrayOf(ValType.I32),
        ),
    ) { _, _ -> longArrayOf(-1) }

    private fun wasmBytes(): ByteArray {
        val fromClasspath = javaClass.classLoader?.getResourceAsStream("sandbox/micropython-wasi.wasm")
        if (fromClasspath != null) return fromClasspath.use { it.readBytes() }
        val candidates = listOf(
            java.io.File("src/main/resources/sandbox/micropython-wasi.wasm"),
            java.io.File("apps/spoke-chat/src/main/resources/sandbox/micropython-wasi.wasm"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("MicroPython is not in the app.")
        return file.readBytes()
    }
}

internal object CodeTools {
    fun run(
        name: String,
        arguments: String,
        workspace: WorkspaceEntry?,
        sandbox: CodeSandbox,
    ): ToolRun {
        val language = when (name) {
            SpokeTools.RUN_JAVASCRIPT.functionName -> CodeJob.JAVASCRIPT
            SpokeTools.RUN_PYTHON.functionName -> CodeJob.PYTHON
            else -> return ToolRun("Unknown tool: $name", error = true)
        }
        return when (val prepared = CodeJobs.prepare(language, arguments, workspace)) {
            is PreparedCode.Failed -> prepared.run
            is PreparedCode.Ready -> {
                val result = sandbox.run(prepared.job)
                val notes = prepared.notes
                val text = if (notes.isEmpty()) {
                    result.text
                } else {
                    notes.joinToString("\n") + "\n\n" + result.text
                }
                ToolRun(CodeLimits.cap(text), error = result.error)
            }
        }
    }
}
