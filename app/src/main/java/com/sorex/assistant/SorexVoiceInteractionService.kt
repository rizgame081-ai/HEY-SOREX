package com.sorex.assistant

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

                val callbackAction = intent.getStringExtra(
                    EXTRA_LAUNCH_CALLBACK_ACTION
                )

                if (activityIntent == null || callbackAction.isNullOrBlank()) {
                    sendLaunchResult(context, callbackAction, false)
                    return
                }

                val sessionArgs = Bundle().apply {
                    putParcelable(EXTRA_ACTIVITY_INTENT, activityIntent)
                    putString(EXTRA_LAUNCH_CALLBACK_ACTION, callbackAction)
                }

                try {
                    // Do not report success here. showSession() is asynchronous.
                    // The session reports the result after startVoiceActivity().
                    showSession(sessionArgs, 0)
                    Log.i(TAG, "Voice activity session requested.")
                } catch (e: Exception) {
                    Log.e(TAG, "Could not show voice session", e)
                    sendLaunchResult(context, callbackAction, false)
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

        const val EXTRA_LAUNCH_CALLBACK_ACTION =
            "com.sorex.assistant.EXTRA_LAUNCH_CALLBACK_ACTION"

        const val EXTRA_LAUNCH_SUCCESS =
            "com.sorex.assistant.EXTRA_LAUNCH_SUCCESS"

        private const val TAG = "SOREX_VOICE"

        internal fun sendLaunchResult(
            context: Context,
            callbackAction: String?,
            success: Boolean
        ) {
            if (callbackAction.isNullOrBlank()) return

            val result = Intent(callbackAction).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_LAUNCH_SUCCESS, success)
            }

            context.sendBroadcast(result)
        }
    }
}
