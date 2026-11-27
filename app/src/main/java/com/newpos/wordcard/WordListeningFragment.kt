package com.newpos.wordcard

import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.newpos.wordcard.data.ListeningQueue
import com.newpos.wordcard.data.readListeningQueue
import com.newpos.wordcard.databinding.FragmentWordListeningBinding
import com.newpos.wordcard.utils.ListeningTts
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WordListeningFragment : Fragment(R.layout.fragment_word_listening) {
    private var binding: FragmentWordListeningBinding? = null
    private var words: ListeningQueue? = null
    private var wordLoad: Job? = null
    private var speech: ListeningTts? = null
    private var playback: Job? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val page = FragmentWordListeningBinding.bind(view)
        binding = page
        speech = ListeningTts(requireContext())
        prepareWords()
        page.listeningPlay.setOnClickListener { startPlayback() }
        page.listeningPause.setOnClickListener { pausePlayback() }
        updatePlaybackButtons(playing = false)
    }

    override fun onPause() {
        // pausePlayback()
        super.onPause()
    }

    override fun onDestroyView() {
        // pausePlayback()
        speech?.close()
        speech = null
        wordLoad?.cancel()
        wordLoad = null
        words = null
        binding = null
        super.onDestroyView()
    }

    private fun prepareWords() {
        val application = requireActivity().application as WordCardApplication
        wordLoad = viewLifecycleOwner.lifecycleScope.launch {
            try {
                application.awaitVocabularyInitialization()
                words = withContext(Dispatchers.IO) { readListeningQueue(application) }
                showCurrentWord()
            } catch (error: SQLiteException) {
                Log.e("WordListening", "Could not load vocabulary for listening", error)
            }
        }
    }

    private fun startPlayback() {
        updatePlaybackButtons(playing = true)
        playback = viewLifecycleOwner.lifecycleScope.launch {
            try {
                playWords()
            } finally {
                if (isActive) updatePlaybackButtons(playing = false)
            }
        }
    }

    private fun pausePlayback() {
        playback?.cancel()
        playback = null
        speech?.stop()
        updatePlaybackButtons(playing = false)
    }

    private fun updatePlaybackButtons(playing: Boolean) {
        val page = binding ?: return
        page.listeningPlay.isEnabled = !playing
        page.listeningPause.isEnabled = playing
        page.listeningPlay.alpha = if (playing) 0.38f else 1f
        page.listeningPause.alpha = if (playing) 1f else 0.38f
    }

    private suspend fun playWords() {
        if (words == null && wordLoad?.isActive != true) prepareWords()
        wordLoad?.join()
        val queue = words ?: return showMessage(R.string.word_listening_load_failed)
        if (queue.current == null) return showMessage(R.string.word_listening_empty)

        val tts = speech ?: ListeningTts(requireContext()).also { speech = it }
        if (!tts.awaitReady()) {
            tts.close()
            speech = null
            return showMessage(R.string.word_listening_speech_failed)
        }

        while (true) {
            val word = queue.current ?: return
            for (language in LANGUAGES) {
                val text = if (language == RUSSIAN) word.russian else word.english
                when (tts.speak(text, language)) {
                    ListeningTts.Result.COMPLETED -> Unit
                    ListeningTts.Result.LANGUAGE_UNAVAILABLE ->
                        return showMessage(R.string.word_listening_language_unavailable)
                    ListeningTts.Result.ERROR -> return showMessage(R.string.word_listening_speech_failed)
                }
            }
            queue.advance()
            showCurrentWord()
            delay(350L)
        }
    }

    private fun showCurrentWord() {
        val word = words?.current ?: return
        binding?.russianWord?.text = word.russian
        binding?.englishTranslation?.text = word.english
    }

    private fun showMessage(@StringRes message: Int) {
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        val RUSSIAN: Locale = Locale.forLanguageTag("ru")
        val LANGUAGES = listOf(RUSSIAN, Locale.ENGLISH, RUSSIAN, Locale.ENGLISH)
    }
}
