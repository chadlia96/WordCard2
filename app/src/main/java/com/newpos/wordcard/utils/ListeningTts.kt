package com.newpos.wordcard.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.MainThread
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

@MainThread
internal class ListeningTts(context: Context) {
    enum class Result { COMPLETED, LANGUAGE_UNAVAILABLE, ERROR }

    private class Request(val id: String, val completed: CompletableDeferred<Result> = CompletableDeferred())

    private val mainHandler = Handler(Looper.getMainLooper())
    private val initialized = CompletableDeferred<Boolean>()
    private var nextId = 0L
    private var pending: Request? = null

    private val engine = TextToSpeech(context.applicationContext) { status ->
        initialized.complete(status == TextToSpeech.SUCCESS)
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) = finish(utteranceId, Result.COMPLETED)

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = finish(utteranceId, Result.ERROR)

        override fun onStop(utteranceId: String?, interrupted: Boolean) = finish(utteranceId, Result.ERROR)
    }

    suspend fun awaitReady(): Boolean {
        val ready = withTimeoutOrNull(10_000L) { initialized.await() } == true
        return ready && engine.setOnUtteranceProgressListener(listener) == TextToSpeech.SUCCESS
    }

    suspend fun speak(text: String, language: Locale, speechRate: Float = 1f): Result {
        if (engine.setLanguage(language) < TextToSpeech.LANG_AVAILABLE) return Result.LANGUAGE_UNAVAILABLE
        engine.setSpeechRate(speechRate)

        val request = Request("listening_${nextId++}")
        pending = request
        try {
            if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, request.id) != TextToSpeech.SUCCESS) {
                return Result.ERROR
            }
            return withTimeoutOrNull(20_000L) { request.completed.await() } ?: Result.ERROR
        } finally {
            if (pending === request) stop()
        }
    }

    fun stop() {
        pending = null
        engine.stop()
    }

    fun close() {
        stop()
        engine.shutdown()
    }

    private fun finish(id: String?, result: Result) {
        mainHandler.post {
            val request = pending ?: return@post
            if (request.id != id) return@post
            pending = null
            request.completed.complete(result)
        }
    }
}
