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
                    finish(runner.stdout(), runner.stderr(), job.outputCap)
                }
        } catch (e: RuntimeException) {
            val message = e.message.orEmpty()
            if (message.startsWith("Timeout")) {
                return CodeResult(CodeLimits.TIMED_OUT, error = true)
            }
            val stdout = message.substringAfter("stdout:", "")
            if (stdout.contains(MARK)) return finish(stdout, "", job.outputCap)
            val stderr = message.substringAfter("stderr:", "").substringBefore("\nstdout:").trim()
            if (stderr.isNotEmpty()) return CodeResult(CodeLimits.cap(stderr, job.outputCap), error = true)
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
            return finish(
                stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8),
                job.outputCap,
            )
        } catch (_: ExecutionCompletedException) {
            return finish(
                stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8),
                job.outputCap,
            )
        } catch (e: WasiExitException) {
            val err = stderr.toString(StandardCharsets.UTF_8).trim()
            val out = stdout.toString(StandardCharsets.UTF_8)
            if (out.contains(MARK)) return finish(out, err, job.outputCap)
            val stopped = err.ifBlank { e.message ?: "The program stopped." }
            return CodeResult(CodeLimits.cap(stopped, job.outputCap), error = true)
        } catch (e: Exception) {
            val err = stderr.toString(StandardCharsets.UTF_8).trim()
            val detail = err.ifBlank { e.message?.lineSequence()?.firstOrNull().orEmpty() }
            val shown = detail.ifBlank { "The program could not be run." }
            return CodeResult(CodeLimits.cap(shown, job.outputCap), error = true)
        } finally {
            wasi.close()
        }
    }

    private fun jsProgram(job: CodeJob): String = buildString {
        append("var inputs = ").append(filesJson(job)).append(";\n")
        append("var outputs = {};\n")
        append("var __openFiles = [];\n")
        append("function __missing(key) {\n")
        append("  var names = Object.keys(inputs);\n")
        append("  var listed = names.length ? names.join(\", \") : \"(none)\";\n")
        append("  throw new Error(\"open(\" + key + \") is not in inputs. Available: \" + listed + \". Pass files=[...] to copy a workspace file.\");\n")
        append("}\n")
        append("function open(path, mode) {\n")
        append("  mode = String(mode || \"r\");\n")
        append("  var writing = mode.indexOf(\"w\") >= 0 || mode.indexOf(\"a\") >= 0 || mode.indexOf(\"x\") >= 0;\n")
        append("  var appending = mode.indexOf(\"a\") >= 0;\n")
        append("  var key = String(path);\n")
        append("  var buf = \"\";\n")
        append("  var done = false;\n")
        append("  var handle = {\n")
        append("    write: function(data) { var text = String(data); buf += text; return text.length; },\n")
        append("    read: function(n) {\n")
        append("      if (!Object.prototype.hasOwnProperty.call(inputs, key)) __missing(key);\n")
        append("      var body = String(inputs[key]);\n")
        append("      if (n === undefined || n === null || n < 0) return body;\n")
        append("      return body.slice(0, n);\n")
        append("    },\n")
        append("    close: function() {\n")
        append("      if (done || !writing) { done = true; return; }\n")
        append("      done = true;\n")
        append("      var base = \"\";\n")
        append("      if (appending) {\n")
        append("        if (Object.prototype.hasOwnProperty.call(outputs, key)) base = String(outputs[key]);\n")
        append("        else if (Object.prototype.hasOwnProperty.call(inputs, key)) base = String(inputs[key]);\n")
        append("      }\n")
        append("      outputs[key] = base + buf;\n")
        append("    }\n")
        append("  };\n")
        append("  if (!writing && !Object.prototype.hasOwnProperty.call(inputs, key)) __missing(key);\n")
        append("  __openFiles.push(handle);\n")
        append("  return handle;\n")
        append("}\n")
        append("var __error = \"\";\n")
        append("try {\n")
        append(job.code).append('\n')
        append("} catch (e) {\n")
        append("  __error = String(e);\n")
        append("}\n")
        append("for (var __i = 0; __i < __openFiles.length; __i++) __openFiles[__i].close();\n")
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
            __open_files = []
            def __missing(key):
                names = ", ".join(str(k) for k in inputs) or "(none)"
                raise KeyError("open(%r) is not in inputs. Available: %s. Pass files=[...] to copy a workspace file." % (key, names))
            def open(path, mode="r", *args, **kwargs):
                mode = "r" if mode is None else str(mode)
                writing = ("w" in mode) or ("a" in mode) or ("x" in mode)
                appending = "a" in mode
                key = str(path)
                class _File:
                    def __init__(self, key=key, writing=writing, appending=appending):
                        self.key = key
                        self.writing = writing
                        self.appending = appending
                        self._buf = ""
                        self._done = False
                        self._pos = 0
                    def write(self, data):
                        text = data if isinstance(data, str) else str(data)
                        self._buf += text
                        return len(text)
                    def read(self, n=-1):
                        if self.key not in inputs:
                            __missing(self.key)
                        body = inputs[self.key]
                        if n is None or n < 0:
                            chunk = body[self._pos:]
                            self._pos = len(body)
                            return chunk
                        chunk = body[self._pos:self._pos + n]
                        self._pos += len(chunk)
                        return chunk
                    def close(self):
                        if self._done or not self.writing:
                            self._done = True
                            return
                        self._done = True
                        base = ""
                        if self.appending:
                            if self.key in outputs:
                                base = outputs[self.key]
                            elif self.key in inputs:
                                base = inputs[self.key]
                        outputs[self.key] = base + self._buf
                    def __enter__(self):
                        return self
                    def __exit__(self, *exc):
                        self.close()
                        return False
                if (not writing) and (key not in inputs):
                    __missing(key)
                opened = _File()
                __open_files.append(opened)
                return opened
            __error = ""
            try:
                exec(__job["code"])
            except Exception as e:
                __error = str(e)
            for __f in __open_files:
                __f.close()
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

    private fun finish(stdout: String, stderr: String, cap: Int): CodeResult {
        val mark = stdout.lastIndexOf(MARK)
        if (mark < 0) {
            val err = stderr.trim()
            val out = CodeLimits.cap(stdout.trim(), cap)
            if (err.isNotEmpty() && out.isEmpty()) return CodeResult(CodeLimits.cap(err, cap), error = true)
            if (out.isEmpty()) return CodeResult(CodeLimits.EMPTY, error = false)
            return CodeResult(out, error = false)
        }
        val printed = stdout.substring(0, mark).trim()
        val payload = stdout.substring(mark + MARK.length).trim()
        val obj = runCatching { JSONObject(payload) }.getOrNull()
        val error = obj?.optString("error").orEmpty().trim()
        val written = readOutputs(obj?.optJSONObject("outputs"), cap)
        return present(printed, error, written, cap)
    }

    private fun readOutputs(obj: JSONObject?, cap: Int): List<ScratchFile> {
        if (obj == null) return emptyList()
        val files = ArrayList<ScratchFile>()
        val keys = obj.keys()
        while (keys.hasNext() && files.size < CodeLimits.MAX_FILES) {
            val key = keys.next()
            if (WorkspacePaths.segments(key).isNullOrEmpty()) continue
            val value = obj.opt(key) ?: continue
            val text = if (value is String) value else value.toString()
            if (text.contains('\u0000')) continue
            files.add(ScratchFile(key, if (text.length > cap) text.take(cap) else text))
        }
        return files
    }

    private fun present(printed: String, error: String, written: List<ScratchFile>, cap: Int): CodeResult {
        val body = StringBuilder()
        if (printed.isNotEmpty()) body.append(printed)
        written.forEach { file ->
            if (body.isNotEmpty()) body.append("\n\n")
            body.append("Wrote ${file.path}:\n${file.text}")
        }
        if (written.isNotEmpty()) {
            if (body.isNotEmpty()) body.append("\n\n")
            val summary = written.joinToString(", ") { file -> "\"${file.path}\" (${file.text.length} chars)" }
            body.append("Created outputs: [$summary] \u2014 call write_file to save to workspace")
        }
        if (error.isNotEmpty()) {
            val shown = if (body.isEmpty()) error else error + "\n\n" + body
            return CodeResult(CodeLimits.cap(shown, cap), error = true)
        }
        val text = body.toString().ifBlank { CodeLimits.EMPTY }
        return CodeResult(CodeLimits.cap(text, cap), error = false)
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
        outputCap: Int = CodeLimits.OUTPUT_CAP,
    ): ToolRun {
        val language = when (name) {
            SpokeTools.RUN_JAVASCRIPT.functionName -> CodeJob.JAVASCRIPT
            SpokeTools.RUN_PYTHON.functionName -> CodeJob.PYTHON
            else -> return ToolRun("Unknown tool: $name", error = true)
        }
        val cap = ResultCaps.clampText(outputCap)
        return when (val prepared = CodeJobs.prepare(language, arguments, workspace)) {
            is PreparedCode.Failed -> prepared.run
            is PreparedCode.Ready -> {
                val result = sandbox.run(prepared.job.copy(outputCap = cap))
                val notes = prepared.notes
                val text = if (notes.isEmpty()) {
                    result.text
                } else {
                    notes.joinToString("\n") + "\n\n" + result.text
                }
                ToolRun(CodeLimits.cap(text, cap), error = result.error)
            }
        }
    }
}
