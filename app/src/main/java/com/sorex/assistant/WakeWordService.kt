package com.sorex.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.openwakeword.OpenWakeWord

class WakeWordService : Service() {

    companion object {
        const val ACTION_START = "com.sorex.assistant.START_LISTENING"
        const val ACTION_STOP = "com.sorex.assistant.STOP_LISTENING"
        private const val CHANNEL_ID = "sorex_wake_word"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "HEY_SOREX"
    }

    private var detector: OpenWakeWord? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startAsForeground()

            if (detector == null) {
                updateNotification("Testing microphone...")

                val audioSamples = testMicrophone()

                Log.i(TAG, "Microphone test passed. Samples: $audioSamples")
                updateNotification(
                    "Microphone OK. Starting wake-word engine..."
                )

                detector = OpenWakeWord.Builder(this)
                    .setModel(OpenWakeWord.BuiltInModel.HEY_MYCROFT)
                    .setThreshold(0.2f)
                    .build()

                detector?.start { score ->
                    Log.i(TAG, "HEY MYCROFT DETECTED: $score")
                    updateNotification(
                        "HEY MYCROFT DETECTED! Score: %.2f".format(score)
                    )
                }

                updateNotification(
                    "Mic OK. Detector startup requested; say Hey Mycroft."
                )
                Log.i(TAG, "Detector start() requested")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Wake-word startup failed", e)
            updateNotification("STARTUP FAILED: ${e.message}")
            detector?.release()
            detector = null
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun testMicrophone(): Int {
        val sampleRate = 16000
        val frameSize = 1280

        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        if (minBuffer <= 0) {
            throw IllegalStateException(
                "Invalid microphone buffer size: $minBuffer"
            )
        }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, frameSize * 4)
        )

        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException(
                    "Android could not initialize microphone"
                )
            }

            recorder.startRecording()

            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException(
                    "Microphone did not enter recording state"
                )
            }

            val samples = ShortArray(frameSize)
            val count = recorder.read(samples, 0, samples.size)

            if (count <= 0) {
                throw IllegalStateException(
                    "Microphone returned audio error: $count"
                )
            }

            return count
        } finally {
            try {
                if (recorder.recordingState ==
                    AudioRecord.RECORDSTATE_RECORDING
                ) {
                    recorder.stop()
                }
            } catch (_: Exception) {
            }

            recorder.release()
        }
    }

    private fun startAsForeground() {
        val notification = buildNotification("Starting...")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HEY SOREX Voice Listening",
                NotificationManager.IMPORTANCE_LOW
            )

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("HEY SOREX")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("HEY SOREX")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
        }
    }

    private fun updateNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }

    override fun onDestroy() {
        detector?.release()
        detector = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
