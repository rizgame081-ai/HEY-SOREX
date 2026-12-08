package com.sorex.assistant

import android.app.PendingIntent

import android.hardware.camera2.CameraManager

import android.hardware.camera2.CameraCharacteristics

import android.content.pm.PackageManager

import android.Manifest

import java.util.Date

import java.text.DateFormat

import android.os.Bundle

import android.provider.AlarmClock

import android.speech.tts.UtteranceProgressListener




import android.os.BatteryManager

import android.media.AudioManager

import android.content.pm.ApplicationInfo

import android.app.AlarmManager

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
import android.speech.tts.TextToSpeech
import java.util.Locale
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.openwakeword.OpenWakeWord
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import org.vosk.android.RecognitionListener as VoskRecognitionListener

class WakeWordService : Service() {

    companion object {
        const val ACTION_START = "com.sorex.assistant.START_LISTENING"
        const val ACTION_STOP = "com.sorex.assistant.STOP_LISTENING"
        private const val CHANNEL_ID = "sorex_wake_word"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "HEY_SOREX"
    }

    private var detector: OpenWakeWord? = null
    private var textToSpeech: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var pendingAcknowledgement = false
    private var afterAcknowledgement: (() -> Unit)? = null
    @Volatile private var handlingCommand = false
    private var voskModel: Model? = null
    private var voskRecognizer: Recognizer? = null
    private var voskSpeechService: SpeechService? = null
    @Volatile private var modelLoading = false
    @Volatile private var commandResultHandled = false
    private val commandHandler = Handler(Looper.getMainLooper())

    private fun initializeSpeech() {
        textToSpeech = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = textToSpeech ?: return@TextToSpeech

                var languageResult = engine.setLanguage(Locale("en", "NG"))
                if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
                    languageResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    languageResult = engine.setLanguage(Locale.US)
                }

                ttsReady = languageResult != TextToSpeech.LANG_MISSING_DATA &&
                    languageResult != TextToSpeech.LANG_NOT_SUPPORTED

                if (ttsReady && pendingAcknowledgement) {
                    pendingAcknowledgement = false
                    speakAcknowledgement()
                }
            } else {
                Log.e(TAG, "Text-to-Speech initialization failed: $status")
                if (pendingAcknowledgement) {
                    pendingAcknowledgement = false
                    completeAcknowledgementAfter(300L)
                }
            }
        }
    }

    private fun completeAcknowledgementAfter(delayMillis: Long) {
        commandHandler.post {
            val callback = afterAcknowledgement ?: return@post
            afterAcknowledgement = null
            commandHandler.postDelayed(callback, delayMillis)
        }
    }

    private fun speakAcknowledgement(onComplete: (() -> Unit)? = null) {
        if (onComplete != null) afterAcknowledgement = onComplete

        if (!ttsReady) {
            pendingAcknowledgement = true
            return
        }

        val engine = textToSpeech
        if (engine == null) {
            completeAcknowledgementAfter(500L)
            return
        }

        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "sorex_wake_ack") {
                        completeAcknowledgementAfter(400L)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == "sorex_wake_ack") {
                        completeAcknowledgementAfter(700L)
                    }
                }
            }
        )

        val result = engine.speak(
            "Yes, I'm listening. How can I help you?",
            TextToSpeech.QUEUE_FLUSH,
            null,
            "sorex_wake_ack"
        )
        if (result == TextToSpeech.ERROR) {
            completeAcknowledgementAfter(700L)
        }
    }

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
        initializeSpeech()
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

                startWakeWordDetector()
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


    private fun startWakeWordDetector() {
        if (detector != null || !handlingCommand.not()) return

        detector = OpenWakeWord.Builder(this)
            .setModelAsset("hey_sorex.onnx")
            .setThreshold(0.01f)
            .build()

        detector?.start { score ->
            if (handlingCommand) return@start
            handlingCommand = true
            Log.i(TAG, "HEY SOREX DETECTED: $score")

            commandHandler.post {
                diagnosticHandler.removeCallbacks(diagnosticRunnable)
                detector?.release()
                detector = null
                updateNotification("HEY SOREX detected. Preparing offline commands...")
                speakAcknowledgement {
                    if (handlingCommand) startOfflineCommandListening()
                }
            }
        }

        updateNotification("Mic OK. Listening for Hey SOREX.")
        Log.i(TAG, "Wake-word detector listening")
        lastDiagnostic = null
        diagnosticHandler.removeCallbacks(diagnosticRunnable)
        diagnosticHandler.postDelayed(diagnosticRunnable, 3000L)
    }

    private fun startOfflineCommandListening() {
        if (voskModel != null) {
            startVoskMicrophoneRecognition()
            return
        }

        if (modelLoading) {
            updateNotification("Preparing the built-in offline speech model...")
            return
        }

        modelLoading = true
        updateNotification("Loading built-in offline English speech model...")

        StorageService.unpack(
            applicationContext,
            "model-en-us",
            "model",
            { loadedModel ->
                modelLoading = false
                if (handlingCommand) {
                    voskModel = loadedModel
                    Log.i(TAG, "Bundled Vosk model loaded")
                    startVoskMicrophoneRecognition()
                } else {
                    loadedModel.close()
                }
            },
            { exception ->
                modelLoading = false
                Log.e(TAG, "Could not load bundled Vosk model", exception)
                finishCommand(
                    "I couldn't load my built-in speech model. " +
                    "Please install the latest HEY SOREX app again."
                )
            }
        )
    }

    private fun startVoskMicrophoneRecognition() {
        val model = voskModel
        if (model == null) {
            finishCommand("My offline speech model is not ready.")
            return
        }

        try {
            commandResultHandled = false

            val recognizer = Recognizer(model, 16000.0f)
            val service = SpeechService(recognizer, 16000.0f)

            voskRecognizer = recognizer
            voskSpeechService = service

            val voskSegments = mutableListOf<String>()

            fun extractVoskText(hypothesis: String): String {
                return try {
                    JSONObject(hypothesis).optString("text").trim()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read Vosk result: $hypothesis", e)
                    ""
                }
            }

            fun mergeVoskText(first: String, second: String): String {
                if (first.isBlank()) return second.trim()
                if (second.isBlank()) return first.trim()

                val a = first.trim().split(Regex("\\s+"))
                val b = second.trim().split(Regex("\\s+"))
                fun normal(word: String) =
                    word.lowercase().trim { !it.isLetterOrDigit() }

                val na = a.map { normal(it) }
                val nb = b.map { normal(it) }

                if (nb.size >= na.size && nb.take(na.size) == na) return second.trim()
                if (na.size >= nb.size && na.take(nb.size) == nb) return first.trim()

                val overlapLimit = minOf(na.size, nb.size)
                var overlap = 0
                for (size in overlapLimit downTo 1) {
                    if (na.takeLast(size) == nb.take(size)) {
                        overlap = size
                        break
                    }
                }

                return (a + b.drop(overlap)).joinToString(" ")
            }

            fun saveVoskSegment(hypothesis: String) {
                val segment = extractVoskText(hypothesis)
                if (segment.isBlank()) return

                val previous = voskSegments.joinToString(" ")
                voskSegments.clear()
                voskSegments.add(mergeVoskText(previous, segment))
                Log.d(TAG, "Vosk speech segment collected: $segment")
            }

            fun executeCollectedVoskSpeech(emptyMessage: String) {
                val complete = voskSegments.joinToString(" ").trim()
                voskSegments.clear()

                if (handlingCommand && !commandResultHandled) {
                    if (complete.isNotBlank()) {
                        Log.i(TAG, "Vosk complete command: $complete")
                        handleVoskHypothesis(JSONObject().put("text", complete).toString())
                    } else {
                        finishCommand(emptyMessage)
                    }
                }
            }

            val listener = object : VoskRecognitionListener {
                override fun onPartialResult(hypothesis: String) {
                    val partial = try {
                        JSONObject(hypothesis).optString("partial").trim()
                    } catch (e: Exception) {
                        ""
                    }

                    if (partial.isNotBlank()) {
                        commandHandler.post {
                            if (handlingCommand && !commandResultHandled) {
                                updateNotification("Hearing: $partial")
                            }
                        }
                    }
                }

                override fun onResult(hypothesis: String) {
                    commandHandler.post {
                        if (handlingCommand && !commandResultHandled) {
                            val recognized = extractVoskText(hypothesis)
                            if (recognized.isNotBlank()) {
                                Log.i(TAG, "Vosk recognized command: $recognized")
                                updateNotification("Recognized: $recognized")
                                handleVoskHypothesis(
                                    JSONObject().put("text", recognized).toString()
                                )
                            }
                        }
                    }
                }

                override fun onFinalResult(hypothesis: String) {
                    commandHandler.post {
                        if (!handlingCommand || commandResultHandled) return@post

                        val finalText = extractVoskText(hypothesis)
                        val collected = voskSegments.joinToString(" ")
                        voskSegments.clear()

                        val complete = mergeVoskText(collected, finalText)
                        if (complete.isNotBlank()) {
                            Log.i(TAG, "Vosk final command: $complete")
                            handleVoskHypothesis(
                                JSONObject().put("text", complete).toString()
                            )
                        } else {
                            finishCommand("I didn't hear a command. Say Hey SOREX to try again.")
                        }
                    }
                }

                override fun onError(exception: Exception) {
                    Log.e(TAG, "Vosk microphone recognition failed", exception)
                    commandHandler.post {
                        executeCollectedVoskSpeech(
                            "I couldn't hear you. Say Hey SOREX to try again."
                        )
                    }
                }

                override fun onTimeout() {
                    commandHandler.post {
                        executeCollectedVoskSpeech(
                            "I didn't hear a command. Say Hey SOREX to try again."
                        )
                    }
                }
            }

            updateNotification("Listening with built-in offline speech recognition...")
            if (!service.startListening(listener)) {
                finishCommand("I couldn't start offline microphone recognition.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not start Vosk recognition", e)
            finishCommand("I couldn't start my built-in offline speech engine.")
        }
    }

    private fun handleVoskHypothesis(hypothesis: String) {
        if (!handlingCommand || commandResultHandled) return

        val spoken = try {
            JSONObject(hypothesis).optString("text").trim()
        } catch (e: Exception) {
            Log.w(TAG, "Could not read Vosk result: $hypothesis", e)
            ""
        }

        if (spoken.isBlank()) return

        commandResultHandled = true
        Log.i(TAG, "Vosk offline command: $spoken")

        commandHandler.post {
            if (handlingCommand) {
                executeOfflineCommand(spoken)
            }
        }
    }

    private fun stopVoskRecognition() {
        val service = voskSpeechService
        voskSpeechService = null

        if (service != null) {
            try {
                service.cancel()
            } catch (e: Exception) {
                Log.w(TAG, "Vosk cancel warning", e)
            }
            try {
                service.shutdown()
            } catch (e: Exception) {
                Log.w(TAG, "Vosk shutdown warning", e)
            }
        }

        val recognizer = voskRecognizer
        voskRecognizer = null
        try {
            recognizer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Vosk recognizer close warning", e)
        }
    }

    private fun executeOfflineCommand(raw: String) {
        val command = raw.trim().lowercase(Locale.ROOT)
        if (command.isBlank()) {
            finishCommand("I didn't hear a command.")
            return
        }

        try {
            when {
                command.contains("show my reminders") ||
                    command.contains("list my reminders") ||
                    command == "list reminders" ||
                    command == "show reminders" -> {
                    finishCommand(ReminderScheduler.list(this))
                }

                command == "cancel all reminders" -> {
                    finishCommand(ReminderScheduler.cancelAll(this))
                }

                command.startsWith("cancel reminder") -> {
                    finishCommand(ReminderScheduler.cancel(this, command))
                }

                command.contains("enable exact reminders") ||
                    command.contains("exact alarm settings") -> {
                    finishCommand(ReminderScheduler.openExactAlarmSettings(this))
                }

                command.startsWith("remind me") -> {
                    finishCommand(ReminderScheduler.create(this, command))
                }

                command.contains("turn on flashlight") ||
                    command.contains("turn on my flashlight") ||
                    command.contains("switch on flashlight") ||
                    command.contains("switch on my flashlight") ||
                    command.contains("turn my flashlight on") ||
                    command.contains("activate flashlight") ||
                    command.contains("torch on") ||
                    command.contains("flashlight on") -> {
                    if (checkSelfPermission(Manifest.permission.CAMERA) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        finishCommand("Please grant camera permission to use the flashlight.")
                    } else {
                        val camera = getSystemService(CameraManager::class.java)
                        val id = camera.cameraIdList.firstOrNull {
                            camera.getCameraCharacteristics(it)
                                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        }

                        if (id == null) {
                            finishCommand("No flashlight is available.")
                        } else {
                            camera.setTorchMode(id, true)
                            finishCommand("Flashlight turned on.")
                        }
                    }
                }

                command.contains("turn off flashlight") ||
                    command.contains("turn off my flashlight") ||
                    command.contains("switch off flashlight") ||
                    command.contains("switch off my flashlight") ||
                    command.contains("turn my flashlight off") ||
                    command.contains("deactivate flashlight") ||
                    command.contains("torch off") ||
                    command.contains("flashlight off") -> {
                    if (checkSelfPermission(Manifest.permission.CAMERA) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        finishCommand("Please grant camera permission to use the flashlight.")
                    } else {
                        val camera = getSystemService(CameraManager::class.java)
                        val id = camera.cameraIdList.firstOrNull {
                            camera.getCameraCharacteristics(it)
                                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                        }

                        if (id == null) {
                            finishCommand("No flashlight is available.")
                        } else {
                            camera.setTorchMode(id, false)
                            finishCommand("Flashlight turned off.")
                        }
                    }
                }

                command.contains("transfer money") ||
                    command.contains("send money") ||
                    command.contains("make a transfer") -> {
                    finishCommand(
                        "I can help you open your bank app. Say open bank app followed by its name. " +
                        "Enter the recipient, amount, PIN and OTP yourself inside your bank app. " +
                        "Check the details and approve the transfer yourself."
                    )
                }

                command.contains("battery") || command.contains("charge") -> {
                    val battery = getSystemService(BATTERY_SERVICE) as BatteryManager
                    val level = battery.getIntProperty(
                        BatteryManager.BATTERY_PROPERTY_CAPACITY
                    )
                    finishCommand(
                        if (level >= 0) "Your battery is at $level percent."
                        else "I couldn't read the battery level."
                    )
                }

                command.contains("what time") || command == "time" ||
                    command.contains("tell me the time") -> {
                    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
                    finishCommand("The time is $time.")
                }

                command.contains("what date") || command == "date" ||
                    command.contains("today's date") -> {
                    val date = DateFormat.getDateInstance(DateFormat.FULL).format(Date())
                    finishCommand("Today is $date.")
                }

                command.contains("volume up") || command.contains("increase volume") -> {
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_RAISE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    finishCommand("Volume increased.")
                }

                command.contains("volume down") || command.contains("decrease volume") -> {
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI
                    )
                    finishCommand("Volume decreased.")
                }

                command.contains("mute volume") || command == "mute" -> {
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_MUTE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    finishCommand("Media volume muted.")
                }

                command.contains("unmute") -> {
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    finishCommand("Media volume unmuted.")
                }

                command.startsWith("set alarm") || command.startsWith("wake me up") -> {
                    val match = Regex(
                        """(?:for|at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?"""
                    ).find(command)

                    if (match == null) {
                        finishCommand("Please say the alarm time, for example, set alarm for 7:30 AM.")
                    } else {
                        var hour = match.groupValues[1].toInt()
                        val minute = match.groupValues[2].ifBlank { "0" }.toInt()
                        val meridiem = match.groupValues[3]

                        if (hour !in 1..12 || minute !in 0..59) {
                            finishCommand("That alarm time is not valid.")
                        } else {
                            if (meridiem == "pm" && hour < 12) hour += 12
                            if (meridiem == "am" && hour == 12) hour = 0

                            val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                                putExtra(AlarmClock.EXTRA_HOUR, hour)
                                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                                putExtra(AlarmClock.EXTRA_MESSAGE, "HEY SOREX alarm")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }

                            if (alarmIntent.resolveActivity(packageManager) != null) {
                                startActivity(alarmIntent)
                                finishCommand("Opening the alarm screen to confirm your alarm.")
                            } else {
                                finishCommand("Your phone does not have a compatible alarm app.")
                            }
                        }
                    }
                }

                command.startsWith("open ") || command.startsWith("launch ") ||
                    command.startsWith("start ") -> {
                    val appName = command
                        .removePrefix("open ")
                        .removePrefix("launch ")
                        .removePrefix("start ")
                        .removePrefix("my bank app ")
                        .removePrefix("bank app ")
                        .trim()

                    if (appName == "bank app" || appName == "my bank app") {
                        finishCommand("Say open bank app followed by the bank name.")
                        return
                    }

                    val apps = packageManager.getInstalledApplications(
                        android.content.pm.PackageManager.GET_META_DATA
                    )
                    val app = apps.firstOrNull {
                        packageManager.getApplicationLabel(it).toString()
                            .lowercase(Locale.ROOT) == appName
                    } ?: apps.firstOrNull {
                        packageManager.getApplicationLabel(it).toString()
                            .lowercase(Locale.ROOT).contains(appName)
                    }

                    val launch = app?.let {
                        packageManager.getLaunchIntentForPackage(it.packageName)
                    }

                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        finishCommand("Opening $appName.")
                    } else {
                        finishCommand("I couldn't find that app on your phone.")
                    }
                }


                command == "open camera" ||
                command == "camera" ||
                command == "launch camera" -> {
                    val cameraIntent = Intent(
                        android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

                    if (cameraIntent.resolveActivity(packageManager) != null) {
                        startActivity(cameraIntent)
                        finishCommand("Opening camera.")
                    } else {
                        finishCommand("I couldn't find a camera app.")
                    }
                }

                command == "open wifi settings" ||
                command == "open wi-fi settings" ||
                command == "wifi settings" ||
                command == "wi-fi settings" -> {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finishCommand("Opening Wi-Fi settings.")
                }

                command == "open bluetooth settings" ||
                command == "bluetooth settings" -> {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finishCommand("Opening Bluetooth settings.")
                }

                command == "open brightness settings" ||
                command == "brightness settings" ||
                command == "change brightness" -> {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finishCommand("Opening display settings. You can adjust brightness there.")
                }

                command == "phone info" ||
                command == "device info" ||
                command == "about this phone" -> {
                    val batteryManager = getSystemService(
                        android.content.Context.BATTERY_SERVICE
                    ) as android.os.BatteryManager
                    val battery = batteryManager.getIntProperty(
                        android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY
                    )
                    val batteryText = if (battery >= 0) "$battery percent" else "unavailable"

                    finishCommand(
                        "Your phone is a ${android.os.Build.MANUFACTURER} " +
                        "${android.os.Build.MODEL}. Android version " +
                        "${android.os.Build.VERSION.RELEASE}. Battery level: $batteryText."
                    )
                }

                command.startsWith("call ") -> {
                    startActivity(
                        Intent(Intent.ACTION_DIAL)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    finishCommand(
                        "Opening the dialer. Choose the contact and confirm the call yourself."
                    )
                }

                command == "help" || command.contains("what can you do") -> {
                    finishCommand(
                        "I can tell you the time, date, battery and phone information; " +
                        "change media volume; control the flashlight; open apps, camera, " +
                        "Wi-Fi, Bluetooth and display settings; open the dialer; set alarms " +
                        "and create or manage reminders."
                    )
                }

                else -> finishCommand(
                    "I heard: $command. I don't recognise that request yet."
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Command failed: $command", e)
            finishCommand("I couldn't complete that command.")
        }
    }

    private fun finishCommand(response: String) {
        stopVoskRecognition()
        updateNotification(response)

        val engine = textToSpeech
        if (engine == null || !ttsReady) {
            commandHandler.postDelayed({
                handlingCommand = false
                startWakeWordDetector()
            }, 1500L)
            return
        }

        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    commandHandler.post {
                        handlingCommand = false
                        startWakeWordDetector()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    commandHandler.post {
                        handlingCommand = false
                        startWakeWordDetector()
                    }
                }
            }
        )

        val result = engine.speak(
            response,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "sorex_command_response"
        )

        if (result == TextToSpeech.ERROR) {
            commandHandler.postDelayed({
                handlingCommand = false
                startWakeWordDetector()
            }, 1500L)
        }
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
        commandHandler.removeCallbacksAndMessages(null)
        handlingCommand = false
        modelLoading = false
        stopVoskRecognition()
        voskModel?.close()
        voskModel = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsReady = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
