package com.sorex.assistant

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.util.Log

class SorexVoiceInteractionService : VoiceInteractionService() {

    private var launchReceiver: BroadcastReceiver? = null

    override fun onReady() {
        super.onReady()

        if (launchReceiver != null) return

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != ACTION_LAUNCH_ACTIVITY) return

                val activityIntent = if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    intent.getParcelableExtra(
                        EXTRA_ACTIVITY_INTENT,
                        Intent::class.java
                    )
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Intent>(
                        EXTRA_ACTIVITY_INTENT
                    )
                }

                if (activityIntent == null) {
                    setResultCode(Activity.RESULT_CANCELED)
                    return
                }

                val sessionArgs = Bundle().apply {
                    putParcelable(EXTRA_ACTIVITY_INTENT, activityIntent)
                }

                try {
                    showSession(sessionArgs, 0)
                    setResultCode(Activity.RESULT_OK)
                    Log.i(TAG, "Voice activity session requested.")
                } catch (e: Exception) {
                    Log.e(TAG, "Could not show voice session", e)
                    setResultCode(Activity.RESULT_CANCELED)
                }
            }
        }

        val filter = IntentFilter(ACTION_LAUNCH_ACTIVITY)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                receiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }

        launchReceiver = receiver
        Log.i(TAG, "HEY SOREX voice interaction service is ready.")
    }

    override fun onShutdown() {
        unregisterLaunchReceiver()
        super.onShutdown()
    }

    override fun onDestroy() {
        unregisterLaunchReceiver()
        super.onDestroy()
    }

    private fun unregisterLaunchReceiver() {
        val receiver = launchReceiver ?: return

        try {
            unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Launch receiver was already unregistered.")
        }

        launchReceiver = null
    }

    companion object {
        const val ACTION_LAUNCH_ACTIVITY =
            "com.sorex.assistant.ACTION_LAUNCH_VOICE_ACTIVITY"

        const val EXTRA_ACTIVITY_INTENT =
            "com.sorex.assistant.EXTRA_VOICE_ACTIVITY_INTENT"

        private const val TAG = "SOREX_VOICE"
    }
}
