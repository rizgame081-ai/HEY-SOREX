package com.sorex.assistant

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.util.Log

class SorexVoiceInteractionSession(
    context: Context
) : VoiceInteractionSession(context) {

    private val appContext = context.applicationContext

    override fun onCreate() {
        super.onCreate()
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)

        val callbackAction = args?.getString(
            SorexVoiceInteractionService.EXTRA_LAUNCH_CALLBACK_ACTION
        )

        val activityIntent = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            args?.getParcelable(
                SorexVoiceInteractionService.EXTRA_ACTIVITY_INTENT,
                Intent::class.java
            )
        } else {
            @Suppress("DEPRECATION")
            args?.getParcelable<Intent>(
                SorexVoiceInteractionService.EXTRA_ACTIVITY_INTENT
            )
        }

        if (activityIntent == null) {
            Log.e(TAG, "Voice session received no activity intent.")
            SorexVoiceInteractionService.sendLaunchResult(
                appContext,
                callbackAction,
                false
            )
            finish()
            return
        }

        try {
            startVoiceActivity(activityIntent)
            Log.i(TAG, "Started requested voice activity.")

            SorexVoiceInteractionService.sendLaunchResult(
                appContext,
                callbackAction,
                true
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not start voice activity", e)

            SorexVoiceInteractionService.sendLaunchResult(
                appContext,
                callbackAction,
                false
            )
        } finally {
            finish()
        }
    }

    companion object {
        private const val TAG = "SOREX_VOICE"
    }
}
