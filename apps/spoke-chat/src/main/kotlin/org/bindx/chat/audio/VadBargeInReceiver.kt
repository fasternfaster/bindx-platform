package org.bindx.chat.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Scripted Step 2.5 exit check: skipped when sdk-vad is not bundled. */
class VadBargeInReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        if (intent?.action != ACTION) return
        Log.i(TAG, "TEST_VAD_BARGE_IN: skipped (sdk-vad not bundled)")
    }

    companion object {
        const val ACTION = "org.bindx.chat.action.TEST_VAD_BARGE_IN"
        private const val TAG = "VadBargeInReceiver"
    }
}
