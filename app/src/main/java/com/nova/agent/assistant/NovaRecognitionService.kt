package com.nova.agent.assistant

import android.content.AttributionSource
import android.content.ContextParams
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import com.nova.agent.graph

/**
 * Android requires an assistant to ship a speech recognizer, and while Nova is the default
 * assistant this becomes the phone's default recognizer for every app. Nova has no recognizer of
 * its own, so this only passes each request to another installed one (Google's when present),
 * never to itself. Audio and results go straight through: nothing is logged, kept or sent to Nova.
 *
 * The caller's identity is chained (setNextAttributionSource), so the privacy indicator and the
 * microphone permission check apply to the app that asked, not to Nova.
 */
class NovaRecognitionService : RecognitionService() {

    /** The request in progress: its recognizer and the app waiting for it. One at a time. */
    private var delegate: SpeechRecognizer? = null
    private var caller: Callback? = null

    /** Recognizers made for support checks and model downloads, destroyed with the service. */
    private val helpers = mutableListOf<SpeechRecognizer>()

    private fun recognizerFor(origin: AttributionSource): Pair<Recognizer, SpeechRecognizer>? {
        val r = RecognizerChoice.pick(AssistantRole.recognizers(this), packageName) ?: return null
        val ctx = createContext(ContextParams.Builder().setNextAttributionSource(origin).build())
        return r to SpeechRecognizer.createSpeechRecognizer(ctx, AssistantRole.component(r))
    }

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        // A new request replaces the old one; the old app is told, not left waiting.
        caller?.takeIf { it !== listener }?.let { old -> runCatching { old.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) } }
        release()
        val found = recognizerFor(listener.callingAttributionSource)
        if (found == null) {
            graph.log.info("RECOGNIZER proxy → none available")
            runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
            return
        }
        val (target, recognizer) = found
        graph.log.info("RECOGNIZER proxy → ${target.packageName}")
        delegate = recognizer
        caller = listener
        recognizer.setRecognitionListener(Forward(listener) { if (delegate === recognizer) release() })
        recognizer.startListening(recognizerIntent)
    }

    override fun onStopListening(listener: Callback) {
        if (listener === caller) delegate?.stopListening()
    }

    override fun onCancel(listener: Callback) {
        if (listener === caller) release()
    }

    override fun onCheckRecognitionSupport(recognizerIntent: Intent, attributionSource: AttributionSource, supportCallback: SupportCallback) {
        val recognizer = recognizerFor(attributionSource)?.second
            ?: return supportCallback.onError(SpeechRecognizer.ERROR_CLIENT)
        helpers += recognizer
        fun done() { if (helpers.remove(recognizer)) recognizer.destroy() }
        recognizer.checkRecognitionSupport(recognizerIntent, mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                runCatching { supportCallback.onSupportResult(recognitionSupport) }; done()
            }
            override fun onError(error: Int) {
                runCatching { supportCallback.onError(error) }; done()
            }
        })
    }

    override fun onTriggerModelDownload(recognizerIntent: Intent, attributionSource: AttributionSource) {
        // Kept until the service is destroyed, so the download isn't cut short.
        val recognizer = recognizerFor(attributionSource)?.second ?: return
        helpers += recognizer
        recognizer.triggerModelDownload(recognizerIntent)
    }

    override fun onDestroy() {
        release()
        helpers.forEach { runCatching { it.destroy() } }
        helpers.clear()
        super.onDestroy()
    }

    private fun release() {
        delegate?.let { runCatching { it.destroy() } }
        delegate = null
        caller = null
    }

    /** Passes every event back to the app that asked; [finished] runs after results or an error. */
    private class Forward(private val to: Callback, private val finished: () -> Unit) : RecognitionListener {
        private fun safely(block: () -> Unit) { runCatching(block) }
        override fun onReadyForSpeech(params: Bundle?) = safely { to.readyForSpeech(params ?: Bundle()) }
        override fun onBeginningOfSpeech() = safely { to.beginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) = safely { to.rmsChanged(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) = safely { if (buffer != null) to.bufferReceived(buffer) }
        override fun onEndOfSpeech() = safely { to.endOfSpeech() }
        override fun onPartialResults(partialResults: Bundle?) = safely { to.partialResults(partialResults ?: Bundle()) }
        override fun onSegmentResults(segmentResults: Bundle) = safely { to.segmentResults(segmentResults) }
        override fun onEndOfSegmentedSession() = safely { to.endOfSegmentedSession() }
        override fun onLanguageDetection(results: Bundle) = safely { to.languageDetection(results) }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        override fun onResults(results: Bundle?) {
            safely { to.results(results ?: Bundle()) }
            finished()
        }
        override fun onError(error: Int) {
            safely { to.error(error) }
            finished()
        }
    }
}
