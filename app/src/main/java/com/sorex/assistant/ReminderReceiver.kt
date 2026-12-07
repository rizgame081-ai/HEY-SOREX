package com.sorex.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("reminder_id", -1)
        if (id < 0) return

        val task = ReminderScheduler.onTriggered(context, id)
            ?: return

        val channelId = "sorex_reminders"
        val manager = context.getSystemService(NotificationManager::class.java)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    "HEY SOREX Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }

        try {
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }

            manager.notify(
                id,
                builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("HEY SOREX reminder")
                    .setContentText(task)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: Exception) {
        }

        val pendingResult = goAsync()
        var speech: TextToSpeech? = null

        speech = TextToSpeech(context.applicationContext) { status ->
            val engine = speech
            if (status != TextToSpeech.SUCCESS || engine == null) {
                engine?.shutdown()
                pendingResult.finish()
                return@TextToSpeech
            }

            engine.setLanguage(Locale.getDefault())
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        engine.shutdown()
                        pendingResult.finish()
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        engine.shutdown()
                        pendingResult.finish()
                    }
                }
            )

            if (engine.speak(
                    "Reminder. $task",
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "sorex_reminder_$id"
                ) == TextToSpeech.ERROR
            ) {
                engine.shutdown()
                pendingResult.finish()
            }
        }
    }
}
