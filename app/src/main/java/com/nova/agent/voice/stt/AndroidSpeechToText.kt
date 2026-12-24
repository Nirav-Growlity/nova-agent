package com.nova.agent.voice.stt

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.nova.agent.assistant.AssistantRole
import com.nova.agent.core.EventLog
import com.nova.agent.core.quietly
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Android SpeechRecognizer, on-device when the phone has it, en-IN, 5-best, partial results
 * and biasing strings. If the on-device engine lacks en-IN we ask it to download the model and
 * fall back to the regular (Google) recognizer for this and later requests.
 * SpeechRecognizer must be created and used on the main thread.
 */
class AndroidSpeechToText(
    private val context: Context,
    private val log: EventLog,
) : SpeechToText {

    /** When the on-device engine last failed on language; retried later in case the model downloaded. */
    @Volatile private var onDeviceFailedAt = 0L
    override val name: String get() = if (preferOnDevice()) "on-device SpeechRecognizer" else "SpeechRecognizer"

    private fun preferOnDevice() =
        System.currentTimeMillis() - onDeviceFailedAt > ON_DEVICE_RETRY_MS &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    override suspend fun listen(request: SttRequest, onPartial: (String) -> Unit): SttResult =
        withContext(Dispatchers.Main) {
            if (preferOnDevice()) {
                val first = attempt(onDevice = true, request, onPartial)
                if (first is Attempt.LanguageProblem) {
                    onDeviceFailedAt = System.currentTimeMillis()
                    log.info("On-device recognizer can't do ${request.language}; requesting model download and using the online recognizer")
                    requestModelDownload(request.language)
                    return@withContext attempt(onDevice = false, request, onPartial).toResult()
                }
                first.toResult()
            } else {
                attempt(onDevice = false, request, onPartial).toResult()
            }
        }

    private sealed class Attempt {
        data class Done(val result: SttResult) : Attempt()
        data object LanguageProblem : Attempt()

        fun toResult(): SttResult = when (this) {
            is Done -> result
            LanguageProblem -> SttResult.Failed("speech language not available")
        }
    }

    private suspend fun attempt(onDevice: Boolean, request: SttRequest, onPartial: (String) -> Unit): Attempt =
        suspendCancellableCoroutine { cont ->
            val recognizer = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            // While Nova is the default assistant, the system default recognizer is Nova's own
            // proxy; go straight to the real one instead (M6).
            else SpeechRecognizer.createSpeechRecognizer(context, AssistantRole.recognizerForNova(context))
            val engineName = if (onDevice) "on-device" else "online"
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            var spoke = false
            fun wordless() = if (spoke) SttResult.NoWords else SttResult.NoSpeech

            fun finish(attempt: Attempt) {
                if (finished) return
                finished = true
                handler.removeCallbacksAndMessages(null)
                quietly { recognizer.destroy() }
                if (cont.isActive) cont.resume(attempt)
            }

            val noSpeech = Runnable {
                quietly { recognizer.cancel() }
                finish(Attempt.Done(SttResult.NoSpeech))
            }
            // Watchdogs: a recognizer service that never calls back must not hang the pipeline.
            val notStarted = Runnable {
                quietly { recognizer.cancel() }
                finish(Attempt.Done(SttResult.Failed("recognizer did not start")))
            }
            val overall = Runnable {
                quietly { recognizer.cancel() }
                finish(Attempt.Done(SttResult.Failed("recognizer timed out", spoke)))
            }

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    handler.removeCallbacks(notStarted)
                    handler.postDelayed(noSpeech, request.noSpeechTimeoutMs)
                }
                override fun onBeginningOfSpeech() {
                    spoke = true
                    handler.removeCallbacks(noSpeech)
                    // Hard cap so a noisy room can't keep us listening forever.
                    handler.postDelayed({ quietly { recognizer.stopListening() } }, MAX_UTTERANCE_MS)
                }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onPartial)
                }

                override fun onResults(results: Bundle?) {
                    val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                    val hyps = texts.mapIndexedNotNull { i, t ->
                        t.takeIf { it.isNotBlank() }?.let { Hypothesis(it.trim(), scores?.getOrNull(i)?.takeIf { s -> s >= 0 }) }
                    }
                    finish(Attempt.Done(if (hyps.isEmpty()) wordless() else SttResult.Heard(hyps, engineName)))
                }

                override fun onError(error: Int) {
                    val attempt = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Attempt.Done(wordless())
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            if (onDevice) Attempt.LanguageProblem else Attempt.Done(SttResult.Failed(errorName(error)))
                        else -> Attempt.Done(SttResult.Failed(errorName(error), spoke))
                    }
                    finish(attempt)
                }
            })

            cont.invokeOnCancellation {
                handler.post {
                    finished = true
                    handler.removeCallbacksAndMessages(null)
                    quietly { recognizer.cancel(); recognizer.destroy() }
                }
            }

            handler.postDelayed(notStarted, START_TIMEOUT_MS)
            handler.postDelayed(overall, START_TIMEOUT_MS + request.noSpeechTimeoutMs + MAX_UTTERANCE_MS + RESULT_GRACE_MS)
            runCatching { recognizer.startListening(buildIntent(request)) }
                .onFailure { finish(Attempt.Done(SttResult.Failed("startListening failed: ${it.message}"))) }
        }

    private fun buildIntent(request: SttRequest) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, request.language)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, request.language)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, request.maxResults)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (request.biasing.isNotEmpty()) {
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(request.biasing.take(MAX_BIASING)))
        }
        request.audioSource?.let { pfd ->
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, request.audioSampleRate)
        }
    }

    private fun requestModelDownload(language: String) {
        quietly {
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer.triggerModelDownload(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            )
            recognizer.destroy()
        }
    }

    private fun errorName(code: Int) = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "audio error"
        SpeechRecognizer.ERROR_CLIENT -> "client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "mic permission missing"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network error"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "recognizer service error"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language not supported"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language unavailable"
        else -> "recognizer error $code"
    }

    private companion object {
        const val MAX_BIASING = 200
        const val MAX_UTTERANCE_MS = 15_000L
        const val START_TIMEOUT_MS = 5_000L
        const val RESULT_GRACE_MS = 5_000L
        const val ON_DEVICE_RETRY_MS = 10 * 60_000L
    }
}
