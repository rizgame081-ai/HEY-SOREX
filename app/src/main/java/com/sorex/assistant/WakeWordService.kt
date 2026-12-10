package com.sorex.assistant

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.service.voice.VoiceInteractionService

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
import android.net.Uri
import android.content.ContentValues
import android.provider.MediaStore
import android.provider.ContactsContract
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
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager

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
    private var speechRecognizer: SpeechRecognizer? = null
    @Volatile private var commandResultHandled = false
    private val commandHandler = Handler(Looper.getMainLooper())
    private var pendingConfirmationAction: (() -> Unit)? = null
    private var pendingCallName: String? = null
    private var pendingCallNumber: String? = null
    private var pendingCallSim: android.telecom.PhoneAccountHandle? = null

    @Volatile private var waitingForCallEnd = false
    @Volatile private var callWasActive = false
    private var callTelephonyManager: TelephonyManager? = null
    private var callStateListener: PhoneStateListener? = null
    private var callStartTimeout: Runnable? = null

    private fun startCallStateMonitoring() {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Phone state permission missing")
            return
        }

        stopCallStateMonitoring(false)
        waitingForCallEnd = true
        callWasActive = false

        val manager = getSystemService(Context.TELEPHONY_SERVICE)
            as TelephonyManager

        val listener = object : PhoneStateListener() {
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                super.onCallStateChanged(state, phoneNumber)

                when (state) {
                    TelephonyManager.CALL_STATE_OFFHOOK,
                    TelephonyManager.CALL_STATE_RINGING -> {
                        callWasActive = true
                        Log.i(TAG, "Call active; wake listener paused")
                    }

                    TelephonyManager.CALL_STATE_IDLE -> {
                        if (callWasActive) {
                            Log.i(TAG, "Call ended; resuming wake listener")
                            stopCallStateMonitoring(false)
                            commandHandler.postDelayed({
                                if (!handlingCommand && !waitingForCallEnd) {
                                    startWakeWordDetector()
                                }
                            }, 1200L)
                        }
                    }
                }
            }
        }

        callTelephonyManager = manager
        callStateListener = listener

        try {
            manager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)

            val timeout = Runnable {
                if (waitingForCallEnd && !callWasActive) {
                    Log.w(TAG, "Call did not connect; restoring wake listener")
                    stopCallStateMonitoring(false)
                    if (!handlingCommand) startWakeWordDetector()
                }
            }

            callStartTimeout = timeout
            commandHandler.postDelayed(timeout, 120000L)
        } catch (e: Exception) {
            Log.e(TAG, "Call-state monitoring failed", e)
            stopCallStateMonitoring(false)
        }
    }

    private fun stopCallStateMonitoring(resume: Boolean) {
        callStartTimeout?.let { commandHandler.removeCallbacks(it) }
        callStartTimeout = null

        try {
            val manager = callTelephonyManager
            val listener = callStateListener
            if (manager != null && listener != null) {
                manager.listen(listener, PhoneStateListener.LISTEN_NONE)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Call listener cleanup warning", e)
        }

        callTelephonyManager = null
        callStateListener = null
        waitingForCallEnd = false
        callWasActive = false

        if (resume && !handlingCommand) startWakeWordDetector()
    }

    private fun applyPreferredVoice(engine: TextToSpeech) {
        val gender = getSharedPreferences("sorex_preferences", MODE_PRIVATE)
            .getString("voice_gender", "female") ?: "female"

        val voices = engine.voices ?: emptySet()
        val selectedVoice = voices.firstOrNull { voice ->
            val name = voice.name.lowercase()
            val isEnglish = voice.locale.language == "en"
            val matches = if (gender == "female") {
                name.contains("female")
            } else {
                name.contains("male") && !name.contains("female")
            }
            isEnglish && matches
        }

        if (selectedVoice != null) {
            engine.voice = selectedVoice
            engine.setPitch(1.0f)
        } else {
            engine.setPitch(if (gender == "male") 0.88f else 1.12f)
        }
        engine.setSpeechRate(1.0f)
    }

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

                if (ttsReady) applyPreferredVoice(engine)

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

        applyPreferredVoice(engine)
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
                updateNotification("HEY SOREX detected. Preparing speech recognition...")
                speakAcknowledgement {
                    if (handlingCommand) startDeviceSpeechRecognition()
                }
            }
        }

        updateNotification("Mic OK. Listening for Hey SOREX.")
        Log.i(TAG, "Wake-word detector listening")
        lastDiagnostic = null
        diagnosticHandler.removeCallbacks(diagnosticRunnable)
        diagnosticHandler.postDelayed(diagnosticRunnable, 3000L)
    }

    private fun startDeviceSpeechRecognition() {
        commandHandler.post {
            if (!handlingCommand) return@post

            stopDeviceSpeechRecognition()
            commandResultHandled = false

            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                commandResultHandled = true
                finishCommand(
                    "Speech recognition is not available on this phone."
                )
                return@post
            }

            val onDeviceAvailable =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)

            var usingOnDeviceRecognition = false

            val recognizer = try {
                if (onDeviceAvailable) {
                    Log.i(TAG, "Using Android on-device speech recognition")
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(this).also {
                        usingOnDeviceRecognition = true
                    }
                } else {
                    Log.w(
                        TAG,
                        "On-device recognition unavailable; using Android system recognizer"
                    )
                    SpeechRecognizer.createSpeechRecognizer(this)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not create preferred speech recognizer", e)
                try {
                    SpeechRecognizer.createSpeechRecognizer(this)
                } catch (fallbackError: Exception) {
                    Log.e(TAG, "Could not create Android speech recognizer", fallbackError)
                    commandResultHandled = true
                    finishCommand("I couldn't start speech recognition on this phone.")
                    return@post
                }
            }

            speechRecognizer = recognizer

            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (handlingCommand) {
                            updateNotification("HEY SOREX is listening for your command...")
                        }
                    }

                    override fun onBeginningOfSpeech() {
                        if (handlingCommand) {
                            updateNotification("Hearing you...")
                        }
                    }

                    override fun onRmsChanged(rmsdB: Float) {}

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        if (handlingCommand) {
                            updateNotification("Processing your command...")
                        }
                    }

                    override fun onError(error: Int) {
                        if (!handlingCommand || commandResultHandled) return

                        commandResultHandled = true

                        val message = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                "I didn't hear a clear command. Please try again."

                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                            SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
                                "This phone's speech service needs an internet connection."

                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                "English speech recognition is not available. Check the phone's speech language settings."

                            else ->
                                "Speech recognition stopped. Please try again."
                        }

                        Log.w(TAG, "Android speech recognition error: $error")
                        finishCommand(message)
                    }

                    override fun onResults(results: Bundle?) {
                        if (!handlingCommand || commandResultHandled) return

                        val alternatives = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.filter { it.isNotBlank() }
                            .orEmpty()

                        val spoken = selectSpeechTranscript(alternatives)

                        if (spoken.isBlank()) {
                            commandResultHandled = true
                            finishCommand("I couldn't understand that command. Please try again.")
                        } else {
                            handleRecognizedSpeech(spoken)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (!handlingCommand || commandResultHandled) return

                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()

                        if (partial.isNotBlank()) {
                            updateNotification("Hearing: $partial")
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                }
            )

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }

            updateNotification(
                if (usingOnDeviceRecognition) {
                    "Listening with on-device speech recognition..."
                } else {
                    "Listening with Android speech recognition..."
                }
            )

            try {
                recognizer.startListening(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Could not start Android speech recognition", e)
                if (!commandResultHandled) {
                    commandResultHandled = true
                    finishCommand("I couldn't start listening. Please try again.")
                }
            }
        }
    }

    private fun handleRecognizedSpeech(spoken: String) {
        if (!handlingCommand || commandResultHandled) return

        val command = spoken.trim()
        if (command.isBlank()) {
            commandResultHandled = true
            finishCommand("I couldn't understand that command. Please try again.")
            return
        }

        commandResultHandled = true
        Log.i(TAG, "Android recognized command: $command")

        if (pendingCallName != null && pendingCallNumber != null &&
            pendingCallSim == null) {
            val choice = normalizeCommand(command)
            val index = when (choice) {
                "sim 1", "sim one", "one", "first sim" -> 0
                "sim 2", "sim two", "two", "second sim" -> 1
                "cancel", "no", "stop" -> -1
                else -> -2
            }

            if (index == -1) {
                pendingCallName = null
                pendingCallNumber = null
                finishCommand("Okay. I cancelled the call.")
                return
            }

            if (index < 0) {
                finishCommand("Please say SIM 1 or SIM 2, or cancel.")
                return
            }

            try {
                val telecom = getSystemService(android.telecom.TelecomManager::class.java)
                val accounts = telecom.callCapablePhoneAccounts
                if (accounts.size <= index) {
                    pendingCallName = null
                    pendingCallNumber = null
                    finishCommand("I couldn't find that SIM account.")
                    return
                }

                pendingCallSim = accounts[index]
                val name = pendingCallName!!
                val number = pendingCallNumber!!
                val sim = index + 1

                pendingConfirmationAction = {
                    val intent = Intent(
                        Intent.ACTION_CALL,
                        Uri.fromParts("tel", number, null)
                    ).apply {
                        putExtra(
                            android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE,
                            pendingCallSim
                        )
                    }
                    pendingCallName = null
                    pendingCallNumber = null
                    pendingCallSim = null
                    launchActivityWithAssistant(
                        intent,
                        "Calling $name using SIM $sim.",
                        "I couldn't place the call. Your phone may require manual SIM selection."
                    )
                }
                finishCommand("Confirm: call $name using SIM $sim? Say yes or no.")
            } catch (e: Exception) {
                Log.e(TAG, "SIM selection failed", e)
                pendingCallName = null
                pendingCallNumber = null
                pendingCallSim = null
                finishCommand("I couldn't select that SIM.")
            }
            return
        }

        val action = pendingConfirmationAction
        if (action != null) {
            when (normalizeCommand(command)) {
                "yes", "yes please", "confirm", "go ahead", "proceed" -> {
                    pendingConfirmationAction = null
                    action.invoke()
                }
                "no", "no thanks", "cancel", "stop" -> {
                    pendingConfirmationAction = null
                    pendingCallName = null
                    pendingCallNumber = null
                    pendingCallSim = null
                    finishCommand("Okay. Cancelled.")
                }
                else -> finishCommand("Please say yes to confirm or no to cancel.")
            }
            return
        }

        executeOfflineCommand(command)
    }

    private fun normalizeCommand(raw: String): String {
        var command = raw.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}+]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        command = command.replace(
            Regex("""^(?:(?:hey sorex|please|kindly|can you|could you|would you|will you)\s+)+"""),
            ""
        )

        command = command.replace(
            Regex("""\s+(?:please|kindly|for me|now|thanks)$"""),
            ""
        ).trim()

        return command
    }

    private fun isFlashlightCommand(command: String, turnOn: Boolean): Boolean {
        val words = command.split(" ").filter { it.isNotBlank() }.toSet()

        val hasDevice =
            words.contains("flashlight") ||
            words.contains("torch") ||
            words.contains("torchlight") ||
            (words.contains("flash") && words.contains("light")) ||
            (words.contains("light") && (words.contains("my") || words.contains("phone")))

        if (!hasDevice) return false

        val direction = if (turnOn) "on" else "off"
        if (!words.contains(direction)) return false

        val actionWords = if (turnOn) {
            setOf("turn", "switch", "activate", "enable", "power", "put", "make")
        } else {
            setOf("turn", "switch", "deactivate", "disable", "power")
        }

        val hasAction = words.any { it in actionWords }
        val directDevicePhrase =
            command.endsWith("torch $direction") ||
            command.endsWith("torchlight $direction") ||
            command.endsWith("flashlight $direction") ||
            (words.contains("my") && command.endsWith("light $direction"))

        return hasAction || directDevicePhrase
    }

    private fun isRecognizedNonSensitiveCommand(raw: String): Boolean {
        val command = normalizeCommand(raw)
        if (command.isBlank()) return false

        return isFlashlightCommand(command, true) ||
            isFlashlightCommand(command, false) ||
            command == "camera" ||
            command == "open camera" ||
            command == "launch camera" ||
            command.contains("take a photo") ||
            command.contains("take a picture") ||
            command.startsWith("open ") ||
            command.startsWith("launch ") ||
            command.startsWith("start ") ||
            command.contains("what is the time") ||
            command.contains("whats the time") ||
            command.contains("tell me the time") ||
            command == "time" ||
            command.contains("what is the date") ||
            command.contains("whats the date") ||
            command.contains("today date") ||
            command == "date" ||
            command.contains("battery") ||
            command.contains("charge") ||
            command.contains("volume up") ||
            command.contains("turn up the volume") ||
            command.contains("increase volume") ||
            command.contains("make the volume louder") ||
            command.contains("volume down") ||
            command.contains("turn down the volume") ||
            command.contains("decrease volume") ||
            command.contains("mute") ||
            command.contains("unmute") ||
            command == "help" ||
            command.contains("what can you do") ||
            command == "phone info" ||
            command == "device info" ||
            command == "about this phone"
    }

    private fun selectSpeechTranscript(alternatives: List<String>): String {
        val candidates = alternatives
            .map { it.trim() }
            .filter { it.isNotBlank() }

        val first = candidates.firstOrNull().orEmpty()
        if (first.isBlank()) return ""

        val firstNormalized = normalizeCommand(first)

        // Never use a lower-ranked transcript to initiate calls,
        // create reminders/alarms, or interpret money-transfer requests.
        val sensitiveCommand =
            firstNormalized.startsWith("call ") ||
            isReminderRequest(firstNormalized) ||
            isAlarmRequest(firstNormalized) ||
            firstNormalized.contains("transfer money") ||
            firstNormalized.contains("send money") ||
            firstNormalized.contains("make a transfer")

        if (sensitiveCommand || isRecognizedNonSensitiveCommand(first)) {
            return first
        }

        return candidates.firstOrNull {
            isRecognizedNonSensitiveCommand(it)
        } ?: first
    }

    private fun stopDeviceSpeechRecognition() {
        val recognizer = speechRecognizer
        speechRecognizer = null

        if (recognizer != null) {
            try {
                recognizer.cancel()
            } catch (e: Exception) {
                Log.w(TAG, "Speech recognizer cancel warning", e)
            }

            try {
                recognizer.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Speech recognizer destroy warning", e)
            }
        }
    }

    private fun launchActivityWithAssistant(
        activityIntent: Intent,
        successMessage: String,
        failureMessage: String
    ) {
        if (activityIntent.action == Intent.ACTION_CALL) {
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
                PackageManager.PERMISSION_GRANTED) {
                finishCommand(
                    "Please grant Phone state permission so I can listen again after your call."
                )
                return
            }
            startCallStateMonitoring()
        }

        val launchIntent = Intent(activityIntent).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // Resolve implicit intents before startVoiceActivity adds CATEGORY_VOICE.
        if (launchIntent.component == null) {
            val resolved = packageManager.resolveActivity(
                launchIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo

            if (resolved != null) {
                launchIntent.component = ComponentName(
                    resolved.packageName,
                    resolved.name
                )
            }
        }

        val assistantComponent = ComponentName(
            this,
            SorexVoiceInteractionService::class.java
        )

        val assistantIsActive = VoiceInteractionService.isActiveService(
            this,
            assistantComponent
        )

        if (!assistantIsActive) {
            try {
                startActivity(launchIntent)
                finishCommand(successMessage)
            } catch (e: Exception) {
                Log.e(TAG, "Activity launch failed", e)
                finishCommand(failureMessage)
            }
            return
        }

        val callbackAction =
            "$packageName.ACTION_VOICE_ACTIVITY_RESULT.${System.nanoTime()}"

        var callbackReceiver: BroadcastReceiver? = null
        var timeoutRunnable: Runnable? = null
        var callbackFinished = false

        val completeBridge: (Boolean) -> Unit = { launched ->
            if (!callbackFinished) {
                callbackFinished = true

                timeoutRunnable?.let {
                    commandHandler.removeCallbacks(it)
                }

                callbackReceiver?.let { receiver ->
                    try {
                        unregisterReceiver(receiver)
                    } catch (e: IllegalArgumentException) {
                        Log.w(TAG, "Voice launch callback was already unregistered.")
                    }
                }

                if (launched) {
                    finishCommand(successMessage)
                } else {
                    // The voice session did not confirm the launch. Try the
                    // ordinary Android launch path instead of claiming success.
                    try {
                        startActivity(launchIntent)
                        finishCommand(successMessage)
                    } catch (e: Exception) {
                        Log.e(TAG, "Voice launch and fallback both failed", e)
                        finishCommand(failureMessage)
                    }
                }
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != callbackAction) return

                val launched = intent.getBooleanExtra(
                    SorexVoiceInteractionService.EXTRA_LAUNCH_SUCCESS,
                    false
                )
                completeBridge(launched)
            }
        }

        callbackReceiver = receiver

        try {
            val filter = IntentFilter(callbackAction)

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
        } catch (e: Exception) {
            Log.e(TAG, "Could not register voice launch callback", e)
            completeBridge(false)
            return
        }

        val timeout = Runnable {
            Log.w(TAG, "Voice activity launch timed out; trying fallback.")
            completeBridge(false)
        }
        timeoutRunnable = timeout
        commandHandler.postDelayed(timeout, 5000L)

        val bridgeIntent = Intent(
            SorexVoiceInteractionService.ACTION_LAUNCH_ACTIVITY
        ).apply {
            setPackage(packageName)
            putExtra(
                SorexVoiceInteractionService.EXTRA_ACTIVITY_INTENT,
                launchIntent
            )
            putExtra(
                SorexVoiceInteractionService.EXTRA_LAUNCH_CALLBACK_ACTION,
                callbackAction
            )
        }

        try {
            sendBroadcast(bridgeIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Could not request voice activity launch", e)
            completeBridge(false)
        }
    }

    private fun isReminderRequest(value: String): Boolean {
        val command = normalizeCommand(value)

        return command.startsWith("remind me") ||
            command.startsWith("remember to ") ||
            command.startsWith("don t let me forget to ") ||
            command.startsWith("dont let me forget to ") ||
            command.startsWith("i need a reminder to ") ||
            command.startsWith("set a reminder to ") ||
            command.startsWith("i need you to remind me")
    }

    private fun isAlarmRequest(value: String): Boolean {
        val command = normalizeCommand(value)

        return command.startsWith("set alarm") ||
            command.startsWith("set an alarm") ||
            command.startsWith("create alarm") ||
            command.startsWith("create an alarm") ||
            command.startsWith("wake me up")
    }

    private fun executeOfflineCommand(raw: String) {
        val command = normalizeCommand(raw)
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

                isReminderRequest(command) -> {
                    finishCommand(ReminderScheduler.create(this, command))
                }

                isFlashlightCommand(command, true) -> {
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

                isFlashlightCommand(command, false) -> {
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

                command.startsWith("whatsapp message to ") ||
                    command.startsWith("message on whatsapp to ") -> {
                    val parsed = Regex(
                        "^.*?to (.+?) saying (.+)$"
                    ).find(command)

                    if (parsed == null) {
                        finishCommand("Say: WhatsApp message to John saying hello.")
                    } else {
                        val target = parsed.groupValues[1].trim()
                        val message = parsed.groupValues[2].trim()
                        val compact = target.replace(Regex("[^+0-9]"), "")
                        val isNumber = Regex("^\\+?\\d{7,15}$").matches(compact)

                        var contact: Pair<String, String>? =
                            if (isNumber) target to compact else null

                        if (!isNumber &&
                            checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
                            PackageManager.PERMISSION_GRANTED) {
                            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI
                                .buildUpon().appendPath(target).build()
                            contentResolver.query(
                                uri,
                                arrayOf(
                                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                    ContactsContract.CommonDataKinds.Phone.NUMBER
                                ),
                                null, null, null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val ni = cursor.getColumnIndexOrThrow(
                                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                                    )
                                    val pi = cursor.getColumnIndexOrThrow(
                                        ContactsContract.CommonDataKinds.Phone.NUMBER
                                    )
                                    val name = cursor.getString(ni) ?: target
                                    val phone = cursor.getString(pi) ?: ""
                                    if (phone.isNotBlank()) contact = name to phone
                                }
                            }
                        }

                        if (contact == null) {
                            finishCommand("I couldn't find that contact. Check the saved name and Contacts permission.")
                        } else {
                            val recipient = contact!!
                            val digits = recipient.second.replace(Regex("[^0-9]"), "")
                            val uri = Uri.parse(
                                "https://wa.me/$digits?text=${Uri.encode(message)}"
                            )

                            pendingConfirmationAction = {
                                val packages = listOf("com.whatsapp", "com.whatsapp.w4b")
                                val installed = packages.firstOrNull {
                                    try {
                                        packageManager.getPackageInfo(it, 0)
                                        true
                                    } catch (_: Exception) {
                                        false
                                    }
                                }
                                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    if (installed != null) setPackage(installed)
                                }
                                launchActivityWithAssistant(
                                    intent,
                                    "WhatsApp is open. Review the message and press Send yourself.",
                                    "I couldn't open WhatsApp."
                                )
                            }

                            finishCommand(
                                "I found ${recipient.first}. The message is: $message. " +
                                "Say yes to open WhatsApp or no to cancel. You will press Send yourself."
                            )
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

                isAlarmRequest(command) -> {
                    val match = Regex(
                        """(?:for|at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?"""
                    ).find(command)

                    if (match == null) {
                        finishCommand("Please say the alarm time, for example, set an alarm for 7:30 AM.")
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
                                launchActivityWithAssistant(
                                    alarmIntent,
                                    "Opening the alarm screen to confirm your alarm.",
                                    "I couldn't open the alarm screen."
                                )
                            } else {
                                finishCommand("Your phone does not have a compatible alarm app.")
                            }
                        }
                    }
                }

                command == "open camera" ||
                command == "camera" ||
                command == "launch camera" ||
                command.contains("take a photo") ||
                command.contains("take a picture") ||
                command.contains("open my camera") ||
                command.contains("launch my camera") -> {
                    val cameraIntent = Intent(
                        android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

                    if (cameraIntent.resolveActivity(packageManager) != null) {
                        launchActivityWithAssistant(
                            cameraIntent,
                            "Opening camera.",
                            "I couldn't open the camera."
                        )
                    } else {
                        finishCommand("I couldn't find a camera app.")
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
                        .removePrefix("my ")
                        .removeSuffix(" app")
                        .trim()

                    if (appName == "bank app" || appName == "my bank app") {
                        finishCommand("Say open bank app followed by the bank name.")
                        return
                    }

                    val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                    }
                    val launchableApps = packageManager.queryIntentActivities(
                        launcherIntent,
                        0
                    )

                    val match = launchableApps.firstOrNull {
                        it.loadLabel(packageManager).toString()
                            .equals(appName, ignoreCase = true)
                    } ?: launchableApps.firstOrNull {
                        it.loadLabel(packageManager).toString()
                            .startsWith(appName, ignoreCase = true)
                    } ?: launchableApps.firstOrNull {
                        it.loadLabel(packageManager).toString()
                            .contains(appName, ignoreCase = true)
                    }

                    val launch = match?.activityInfo?.let { info ->
                        Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_LAUNCHER)
                            setClassName(info.packageName, info.name)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }

                    if (launch != null) {
                        launchActivityWithAssistant(
                            launch,
                            "Opening $appName.",
                            "I couldn't open $appName. Please check that HEY SOREX is your default assistant."
                        )
                    } else {
                        finishCommand("I couldn't find that app on your phone.")
                    }
                }


                command == "open wifi settings" ||
                command == "open wi-fi settings" ||
                command == "wifi settings" ||
                command == "wi-fi settings" -> {
                    launchActivityWithAssistant(
                        Intent(android.provider.Settings.ACTION_WIFI_SETTINGS),
                        "Opening Wi-Fi settings.",
                        "I couldn't open Wi-Fi settings."
                    )
                }

                command == "open bluetooth settings" ||
                command == "bluetooth settings" -> {
                    launchActivityWithAssistant(
                        Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS),
                        "Opening Bluetooth settings.",
                        "I couldn't open Bluetooth settings."
                    )
                }

                command == "open brightness settings" ||
                command == "brightness settings" ||
                command == "change brightness" -> {
                    launchActivityWithAssistant(
                        Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS),
                        "Opening display settings. You can adjust brightness there.",
                        "I couldn't open display settings."
                    )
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
                    val target = command.removePrefix("call").trim()

                    if (target.isBlank()) {
                        finishCommand("Say call followed by a contact name or phone number.")
                        return
                    }

                    if (checkSelfPermission(Manifest.permission.CALL_PHONE) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        finishCommand("Please grant Phone permission to allow direct calls.")
                        return
                    }

                    val compactNumber = target.replace(Regex("[^+0-9]"), "")
                    val isPhoneNumber =
                        Regex("^\\+?\\d{7,15}$").matches(compactNumber)

                    val resolvedContact: Pair<String, String> =
                        if (isPhoneNumber) {
                            target to compactNumber
                        } else {
                            if (checkSelfPermission(Manifest.permission.READ_CONTACTS) !=
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                finishCommand("Please grant Contacts permission to call people by name.")
                                return
                            }

                            val matches = mutableListOf<Pair<String, String>>()
                            val contactUri =
                                ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI
                                    .buildUpon()
                                    .appendPath(target)
                                    .build()

                            val projection = arrayOf(
                                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                ContactsContract.CommonDataKinds.Phone.NUMBER
                            )

                            contentResolver.query(
                                contactUri,
                                projection,
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                val nameIndex = cursor.getColumnIndexOrThrow(
                                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                                )
                                val numberIndex = cursor.getColumnIndexOrThrow(
                                    ContactsContract.CommonDataKinds.Phone.NUMBER
                                )

                                while (cursor.moveToNext()) {
                                    val name = cursor.getString(nameIndex) ?: target
                                    val number = cursor.getString(numberIndex) ?: ""
                                    if (number.isNotBlank()) {
                                        matches.add(name to number)
                                    }
                                }
                            }

                            val exactMatches = matches.filter {
                                it.first.equals(target, ignoreCase = true)
                            }
                            val candidates =
                                if (exactMatches.isNotEmpty()) exactMatches else matches
                            val distinctNames = candidates.map { it.first }
                                .distinctBy { it.lowercase(Locale.ROOT) }
                            val distinctNumbers = candidates.map { it.second }.distinct()

                            when {
                                candidates.isEmpty() -> {
                                    finishCommand("I couldn't find that contact. Please say the person's saved name or phone number.")
                                    return
                                }
                                distinctNames.size > 1 || distinctNumbers.size > 1 -> {
                                    finishCommand("I found more than one matching contact or number. Please say the person's full name.")
                                    return
                                }
                                else -> candidates.first()
                            }
                        }

                    val phoneNumber = resolvedContact.second
                    if (checkSelfPermission(Manifest.permission.CALL_PHONE) !=
                        PackageManager.PERMISSION_GRANTED ||
                        checkSelfPermission(Manifest.permission.READ_PHONE_STATE) !=
                        PackageManager.PERMISSION_GRANTED) {
                        finishCommand("Please grant Phone and Phone state permissions first.")
                        return
                    }

                    pendingCallName = resolvedContact.first
                    pendingCallNumber = phoneNumber
                    pendingCallSim = null
                    finishCommand(
                        "I found ${resolvedContact.first}. Would you like to use SIM 1 or SIM 2?"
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
        stopDeviceSpeechRecognition()
        updateNotification(response)

        fun completeResponse() {
            handlingCommand = false
            if (!waitingForCallEnd) {
                startWakeWordDetector()
            } else {
                Log.i(TAG, "Wake listener remains paused until call ends")
            }
        }

        val engine = textToSpeech
        if (engine == null || !ttsReady) {
            commandHandler.postDelayed({ completeResponse() }, 1500L)
            return
        }

        applyPreferredVoice(engine)
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}

                override fun onDone(utteranceId: String?) {
                    commandHandler.post { completeResponse() }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    commandHandler.post { completeResponse() }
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
            commandHandler.postDelayed({ completeResponse() }, 1500L)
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
        stopCallStateMonitoring(false)
        diagnosticHandler.removeCallbacks(diagnosticRunnable)
        detector?.release()
        detector = null
        commandHandler.removeCallbacksAndMessages(null)
        handlingCommand = false
        stopDeviceSpeechRecognition()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsReady = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
