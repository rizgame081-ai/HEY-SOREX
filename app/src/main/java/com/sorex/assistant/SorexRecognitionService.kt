package com.sorex.assistant

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Compatibility adapter for Android versions that require a recognitionService
 * in VoiceInteractionService metadata. It delegates recognition to the phone's
 * configured system speech recognizer.
 */
class SorexRecognitionService : RecognitionService() {

    private var activeRecognizer: SpeechRecognizer? = null
    private var activeCallback: RecognitionService.Callback? = null

    override fun onStartListening(
        recognizerIntent: Intent,
        listener: RecognitionService.Callback
    ) {
        releaseActiveRecognizer()

        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            activeRecognizer = recognizer
            activeCallback = listener

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (isCurrent(listener)) listener.readyForSpeech(params)
                }

                override fun onBeginningOfSpeech() {
                    if (isCurrent(listener)) listener.beginningOfSpeech()
                }

                override fun onRmsChanged(rmsdB: Float) {
                    if (isCurrent(listener)) listener.rmsChanged(rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) {
                    if (isCurrent(listener) && buffer != null) {
                        listener.bufferReceived(buffer)
                    }
                }

                override fun onEndOfSpeech() {
                    if (isCurrent(listener)) listener.endOfSpeech()
                }

                override fun onError(error: Int) {
                    if (isCurrent(listener)) {
                        listener.error(error)
                        releaseActiveRecognizer()
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (isCurrent(listener)) {
                        listener.results(results)
                        releaseActiveRecognizer()
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (isCurrent(listener)) listener.partialResults(partialResults)
                }

            override fun onEvent(eventType: Int, params: Bundle?) {
                // Required by Android RecognitionListener; no matching callback API exists here.
            }
        })

            recognizer.startListening(Intent(recognizerIntent))
        } catch (e: Exception) {
            Log.e(TAG, "Could not delegate speech recognition", e)
            releaseActiveRecognizer()
            listener.error(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    override fun onStopListening(listener: RecognitionService.Callback) {
        if (isCurrent(listener)) {
            try {
                activeRecognizer?.stopListening()
            } catch (e: Exception) {
                Log.e(TAG, "Could not stop delegated recognition", e)
                releaseActiveRecognizer()
                listener.error(SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    override fun onCancel(listener: RecognitionService.Callback) {
        if (isCurrent(listener)) {
            try {
                activeRecognizer?.cancel()
            } catch (e: Exception) {
                Log.w(TAG, "Could not cancel delegated recognition", e)
            } finally {
                releaseActiveRecognizer()
            }
        }
    }

    override fun onDestroy() {
        releaseActiveRecognizer()
        super.onDestroy()
    }

    private fun isCurrent(listener: RecognitionService.Callback): Boolean {
        return activeCallback === listener && activeRecognizer != null
    }

    private fun releaseActiveRecognizer() {
        val recognizer = activeRecognizer
        activeRecognizer = null
        activeCallback = null

        try {
            recognizer?.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Speech recognizer cleanup warning", e)
        }
    }

    companion object {
        private const val TAG = "SOREX_RECOGNITION"
    }
}
