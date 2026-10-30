package org.bindx.runtime.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bindx.runtime.BindXApplication

/**
 * BroadcastReceiver for automated ADB-driven integration tests.
 * Enables tests to reset or revoke authorizations deterministically without manual database tampering.
 * Protected by android.permission.DUMP so only ADB shell (UID 2000) or privileged/system processes can dispatch to it.
 *
 * Action bodies live in [TestControlIpcHarness], [TestControlModelAdmin],
 * [TestControlAudioProbes], and [TestControlInferenceProbe].
 */
class TestControlReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "TestControlReceiver"
        const val ACTION_REVOKE_APP = "org.bindx.runtime.ACTION_REVOKE_APP"
        const val ACTION_CLEAR_ALL_AUTH = "org.bindx.runtime.ACTION_CLEAR_ALL_AUTH"
        const val ACTION_RESCAN_MODELS = "org.bindx.runtime.ACTION_RESCAN_MODELS"
        const val ACTION_CONFIGURE_FOLDER = "org.bindx.runtime.ACTION_CONFIGURE_FOLDER"
        const val ACTION_CLEAR_MODELS = "org.bindx.runtime.ACTION_CLEAR_MODELS"
        const val ACTION_FAST_WIPE_MODELS = "org.bindx.runtime.ACTION_FAST_WIPE_MODELS"
        const val ACTION_RESTORE_MODELS = "org.bindx.runtime.ACTION_RESTORE_MODELS"
        const val ACTION_ACTUAL_WIPE_MODELS = "org.bindx.runtime.ACTION_ACTUAL_WIPE_MODELS"
        const val ACTION_GRANT_APP = "org.bindx.runtime.ACTION_GRANT_APP"
        const val ACTION_TEST_TTS = "org.bindx.runtime.ACTION_TEST_TTS"
        const val ACTION_TEST_STT = "org.bindx.runtime.ACTION_TEST_STT"
        const val ACTION_TEST_SHERPA_STT = "org.bindx.TEST_SHERPA_STT"
        const val ACTION_TEST_SHERPA_STT_ALT = "org.bindx.runtime.ACTION_TEST_SHERPA_STT"
        const val ACTION_TEST_AUDIO_STREAM = "org.bindx.TEST_AUDIO_STREAM"
        const val ACTION_TEST_AUDIO_STREAM_ALT = "org.bindx.runtime.ACTION_TEST_AUDIO_STREAM"
        const val ACTION_TEST_INFERENCE = "org.bindx.runtime.ACTION_TEST_INFERENCE"
        const val ACTION_TEST_WORKER_SELF_TERMINATE = "org.bindx.runtime.ACTION_TEST_WORKER_SELF_TERMINATE"
        const val ACTION_CLEAR_AUDIT_LOGS = "org.bindx.runtime.ACTION_CLEAR_AUDIT_LOGS"
        const val ACTION_TEST_IPC_002 = "org.bindx.TEST_IPC_002"
        const val ACTION_TEST_IPC_002_ALT = "org.bindx.runtime.ACTION_TEST_IPC_002"
        const val ACTION_TEST_IPC_003 = "org.bindx.TEST_IPC_003"
        const val ACTION_TEST_IPC_003_ALT = "org.bindx.runtime.ACTION_TEST_IPC_003"
        const val ACTION_TEST_IPC_PIPE_NORMAL = "org.bindx.TEST_IPC_PIPE_NORMAL"
        const val ACTION_TEST_IPC_PIPE_TRUNCATE = "org.bindx.TEST_IPC_PIPE_TRUNCATE"
        const val ACTION_TEST_IPC_PIPE_MISMATCH = "org.bindx.TEST_IPC_PIPE_MISMATCH"
        const val ACTION_TEST_IPC_KILL_MID_TURN = "org.bindx.TEST_IPC_KILL_MID_TURN"
        const val ACTION_TEST_IPC_BG_CLEAN_DEATH = "org.bindx.TEST_IPC_BG_CLEAN_DEATH"
        const val ACTION_TEST_IPC_LOW_MEM_NOTIF = "org.bindx.TEST_IPC_LOW_MEM_NOTIF"
        const val ACTION_TEST_EPCONTEXT = "org.bindx.runtime.ACTION_TEST_EPCONTEXT"
        const val ACTION_SET_GPU_MARGIN = "org.bindx.runtime.ACTION_SET_GPU_MARGIN"
        const val EXTRA_PACKAGE_NAME = "package_name"
        const val EXTRA_FOLDER_URI = "folder_uri"
        const val EXTRA_MARGIN_MB = "margin_mb"
    }

    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "RECEIVED broadcast: ${intent.action}")
        Log.i("TC-IPC-002", "RECEIVED broadcast: ${intent.action} - starting test")
        val app = context.applicationContext as? BindXApplication ?: return
        val scope = CoroutineScope(Dispatchers.IO)

        when (intent.action) {
            ACTION_TEST_IPC_PIPE_NORMAL -> {
                scope.launch { TestControlIpcHarness.runSprint5PipeNormal(context, app) }
            }

            ACTION_TEST_IPC_PIPE_TRUNCATE -> {
                TestControlIpcHarness.runSprint5PipeTruncate()
            }

            ACTION_TEST_IPC_PIPE_MISMATCH -> {
                TestControlIpcHarness.runSprint5PipeMismatch()
            }

            ACTION_TEST_IPC_KILL_MID_TURN -> {
                scope.launch { TestControlIpcHarness.runSprint5KillMidTurn(context, app) }
            }

            ACTION_TEST_IPC_BG_CLEAN_DEATH -> {
                TestControlIpcHarness.runSprint5BgCleanDeath(context)
            }

            ACTION_TEST_IPC_LOW_MEM_NOTIF -> {
                TestControlIpcHarness.runSprint5LowMemoryNotification(context)
            }

            ACTION_TEST_IPC_003, ACTION_TEST_IPC_003_ALT -> {
                scope.launch { TestControlIpcHarness.runIpc003(context, app) }
            }

            ACTION_TEST_IPC_002, ACTION_TEST_IPC_002_ALT -> {
                scope.launch { TestControlIpcHarness.runIpc002(context, app) }
            }

            ACTION_FAST_WIPE_MODELS -> {
                TestControlModelAdmin.runFastWipeModels(app, scope)
            }

            ACTION_RESTORE_MODELS -> {
                TestControlModelAdmin.runRestoreModels(app, scope)
            }

            ACTION_ACTUAL_WIPE_MODELS -> {
                TestControlModelAdmin.runActualWipeModels(app, scope)
            }

            ACTION_CONFIGURE_FOLDER -> {
                TestControlModelAdmin.runConfigureFolder(context, app, intent, scope)
            }

            ACTION_CLEAR_AUDIT_LOGS -> {
                TestControlModelAdmin.runClearAuditLogs(app, scope)
            }

            ACTION_CLEAR_MODELS -> {
                TestControlModelAdmin.runClearModels(app, scope)
            }

            ACTION_REVOKE_APP -> {
                TestControlModelAdmin.runRevokeApp(app, intent, scope)
            }

            ACTION_CLEAR_ALL_AUTH -> {
                TestControlModelAdmin.runClearAllAuth(app, scope)
            }

            ACTION_RESCAN_MODELS -> {
                TestControlModelAdmin.runRescanModels(app, scope)
            }

            ACTION_GRANT_APP -> {
                TestControlModelAdmin.runGrantApp(context, app, intent, scope)
            }

            ACTION_TEST_TTS -> {
                TestControlAudioProbes.runTestTts(app, intent, scope)
            }

            ACTION_TEST_STT -> {
                TestControlAudioProbes.runTestStt(app, intent, scope)
            }

            ACTION_TEST_SHERPA_STT, ACTION_TEST_SHERPA_STT_ALT -> {
                TestControlAudioProbes.runTestSherpaStt(app, intent, scope)
            }

            ACTION_TEST_AUDIO_STREAM, ACTION_TEST_AUDIO_STREAM_ALT -> {
                // goAsync keeps the Hub process out of the cached/frozen state while the
                // probe waits on cold-start STT load (emulator freezer otherwise stalls it).
                val pendingResult = goAsync()
                TestControlAudioProbes.runTestAudioStream(context, app, intent, scope, pendingResult)
            }

            ACTION_TEST_INFERENCE -> {
                val pendingResult = goAsync()
                TestControlInferenceProbe.run(context, app, intent, scope, pendingResult)
            }

            ACTION_TEST_WORKER_SELF_TERMINATE -> {
                scope.launch {
                    val worker = app.workerProcessManager.getWorker()
                    if (worker == null) {
                        Log.e(TAG, "WORKER_SELF_TERMINATE_FAILED: no worker")
                        return@launch
                    }
                    try {
                        worker.runDiagnostic("WORKER_SELF_TERMINATE", android.os.Bundle())
                    } catch (e: Exception) {
                        Log.i(TAG, "WORKER_SELF_TERMINATE_DISPATCHED: ${e.message}")
                    }
                }
            }

            ACTION_TEST_EPCONTEXT -> {
                val pendingResult = goAsync()
                scope.launch {
                    try {
                        val args = android.os.Bundle().apply {
                            putString("dir", intent.getStringExtra("dir"))
                            putString("prompt", intent.getStringExtra("prompt"))
                            putString("image", intent.getStringExtra("image"))
                            putString("mask", intent.getStringExtra("mask"))
                            putString("steps", intent.getStringExtra("steps"))
                            putString("strength", intent.getStringExtra("strength"))
                            putString("passes", intent.getStringExtra("passes"))
                            putString("frames", intent.getStringExtra("frames"))
                        }
                        // probe: EPCONTEXT_CHECK (default), LFM3_DEPTH_CHECK, INPAINT_INPUTS_CHECK,
                        // INPAINT_E2E_CHECK or RAW_DECODE_CHECK.
                        val probe = intent.getStringExtra("probe") ?: "EPCONTEXT_CHECK"
                        val result = app.workerProcessManager.awaitWorker(app).runDiagnostic(probe, args)
                        Log.i(TAG, "TEST_EPCONTEXT_RESULT: $result")
                    } catch (e: Exception) {
                        Log.e(TAG, "TEST_EPCONTEXT_FAILED: ${e.message}", e)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_SET_GPU_MARGIN -> {
                val marginMb = intent.getIntExtra(EXTRA_MARGIN_MB, org.bindx.runtime.engine.LiteRtAccelAffordance.DEFAULT_MARGIN_MB)
                org.bindx.runtime.engine.LiteRtAccelAffordance.setMarginMb(context, marginMb)
                Log.i(TAG, "LITERT_GPU_MARGIN_UPDATED: set to ${marginMb}MB")
            }
        }
    }
}
