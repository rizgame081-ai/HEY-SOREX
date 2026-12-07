package com.sorex.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.ContentValues
import android.provider.MediaStore
import android.os.Environment
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.util.Log
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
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

    private val diagnosticHandler = Handler(Looper.getMainLooper())
    private var lastDiagnostic: String? = null

    private val diagnosticRunnable = object : Runnable {
        override fun run() {
            if (detector == null) return

            val status = getDetectorStatus()

            if (status != lastDiagnostic) {
                lastDiagnostic = status
                Log.i(TAG, status)
                updateNotification(status)
            }

            diagnosticHandler.postDelayed(this, 2000L)
        }
    }

    private fun testWakeWordModel(): String {
        return try {
            val modelBytes = assets.open("hey_sorex.onnx").use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()

            try {
                val session = env.createSession(modelBytes, options)
                try {
                    "MODEL OK: ${session.inputNames.joinToString()}"
                } finally {
                    session.close()
                }
            } finally {
                options.close()
            }
        } catch (e: Exception) {
            val details = e.stackTraceToString()

            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "wakeword-test-new.txt")
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }

                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values
                ) ?: error("Could not create error file")

                contentResolver.openOutputStream(uri)?.use {
                    it.write(details.toByteArray(Charsets.UTF_8))
                } ?: error("Could not write error file")

                val completed = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                contentResolver.update(uri, completed, null, null)
            }.onFailure {
                Log.e(TAG, "Could not export ONNX error to Downloads", it)
            }

            Log.e(TAG, "Direct wake-word ONNX test failed", e)
            "MODEL FAIL: ${e.javaClass.simpleName}: ${e.message}. Full details saved to wakeword-error.txt"
        }
    }

    private fun getDetectorStatus(): String {
        return try {
            val current = detector
                ?: return "Detector not available"

            val type = current.javaClass

            val threadField = type.getDeclaredField("processingThread")
            threadField.isAccessible = true
            val thread = threadField.get(current) as? Thread

            val audioField = type.getDeclaredField("audioRecord")
            audioField.isAccessible = true
            val audio = audioField.get(current) as? AudioRecord

            val runningField = type.getDeclaredField("isRunning")
            runningField.isAccessible = true
            val running = runningField.getBoolean(current)

            val threadStatus =
                if (thread?.isAlive == true) "THREAD ALIVE"
                else "THREAD STOPPED"

            val micStatus =
                if (audio?.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    "MIC RECORDING"
                else "MIC NOT RECORDING"

            val micCode = if (audio?.recordingState == AudioRecord.RECORDSTATE_RECORDING) "M1" else "M0"
            val threadCode = if (thread?.isAlive == true) "T1" else "T0"
            val runningCode = if (running) "R1" else "R0"

            fun modelLoaded(name: String): String {
                return try {
                    val field = type.getDeclaredField(name)
                    field.isAccessible = true
                    if (field.get(current) != null) "1" else "0"
                } catch (_: Exception) {
                    "?"
                }
            }

            "STATUS $micCode $threadCode $runningCode " +
                "A${modelLoaded("ortEnv")} B${modelLoaded("melSpecSession")} " +
                "C${modelLoaded("embeddingSession")} D${modelLoaded("wakeWordSession")} " +
                "S${"%.3f".format(current.latestScore)}"
        } catch (e: Exception) {
            "DIAGNOSTIC ERROR: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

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

                val modelTest = testWakeWordModel()
                Log.i(TAG, modelTest)

                if (!modelTest.startsWith("MODEL OK")) {
                    updateNotification(modelTest)
                    return START_STICKY
                }

                detector = OpenWakeWord.Builder(this)
                    .setModelAsset("hey_sorex.onnx")
                    .setThreshold(0.01f)
                    .build()

                detector?.start { score ->
                    Log.i(TAG, "HEY SOREX DETECTED: $score")
                    updateNotification(
                        "HEY SOREX DETECTED! Score: %.2f".format(score)
                    )
                }

                updateNotification(
                    "Mic OK. Listening for Hey SOREX."
                )
                Log.i(TAG, "Detector start() requested")
                lastDiagnostic = null
                diagnosticHandler.removeCallbacks(diagnosticRunnable)
                diagnosticHandler.postDelayed(diagnosticRunnable, 3000L)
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
                .setContentText(message.take(100))
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("HEY SOREX")
                .setContentText(message.take(100))
                .setStyle(Notification.BigTextStyle().bigText(message))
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
        diagnosticHandler.removeCallbacks(diagnosticRunnable)
        detector?.release()
        detector = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
