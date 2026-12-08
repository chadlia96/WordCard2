package com.newpos.wordcard

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteException
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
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
    private var singleSpeak: Job? = null
    private var playbackSpeedDialog: AlertDialog? = null
    private var notificationVisible = false
    private var notificationReceiverRegistered = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && notificationVisible) updateNotification(isPlaying)
        }

    private val notificationActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY -> if (!isPlaying) startPlayback()
                ACTION_PAUSE -> if (isPlaying) pausePlayback()
            }
        }
    }

    private val isPlaying: Boolean
        get() = playback?.isActive == true

    private val preferences by lazy {
        requireContext().applicationContext.getSharedPreferences("word_cards", Context.MODE_PRIVATE)
    }

    private var playbackSpeed: Float
        get() = preferences.getFloat(PLAYBACK_SPEED, 1f)
        set(value) {
            preferences.edit().putFloat(PLAYBACK_SPEED, value).apply()
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val page = FragmentWordListeningBinding.bind(view)
        binding = page
        speech = ListeningTts(requireContext())
        createNotificationChannel()
        registerNotificationActionReceiver()
        prepareWords()
        page.playbackSpeed.setOnClickListener { showPlaybackSpeed() }
        page.russianWord.setOnClickListener { onRussianWordClick() }
        page.englishTranslation.setOnClickListener { onEnglishTranslationClick() }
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
        unregisterNotificationActionReceiver()
        cancelPlaybackNotification()
        playbackSpeedDialog?.dismiss()
        playbackSpeedDialog = null
        singleSpeak?.cancel()
        singleSpeak = null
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

    private fun showPlaybackSpeed() {
        val slider = Slider(requireContext()).apply {
            valueFrom = 0.5f
            valueTo = 2f
            stepSize = 0.1f
            value = playbackSpeed.coerceIn(0.5f, 2f)
            labelBehavior = LabelFormatter.LABEL_GONE
            contentDescription = getString(R.string.playback_speed)
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.playback_speed_value, slider.value))
            .setView(slider)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        slider.addOnChangeListener { _, speed, fromUser ->
            if (fromUser) {
                playbackSpeed = speed
                dialog.setTitle(getString(R.string.playback_speed_value, speed))
            }
        }
        dialog.setOnDismissListener { playbackSpeedDialog = null }
        playbackSpeedDialog = dialog
        dialog.show()
    }

    private fun onRussianWordClick() {
        if (isPlaying) return
        val word = words?.current ?: return
        singleSpeak?.cancel()
        singleSpeak = viewLifecycleOwner.lifecycleScope.launch {
            val tts = ensureSpeechReady() ?: return@launch
            when (tts.speak(word.russian, RUSSIAN, playbackSpeed)) {
                ListeningTts.Result.COMPLETED -> Unit
                ListeningTts.Result.LANGUAGE_UNAVAILABLE ->
                    showMessage(R.string.word_listening_language_unavailable)
                ListeningTts.Result.ERROR -> showMessage(R.string.word_listening_speech_failed)
            }
        }
    }

    private fun onEnglishTranslationClick() {
        if (isPlaying) return
    }

    private suspend fun ensureSpeechReady(): ListeningTts? {
        val tts = speech ?: ListeningTts(requireContext()).also { speech = it }
        if (!tts.awaitReady()) {
            tts.close()
            speech = null
            showMessage(R.string.word_listening_speech_failed)
            return null
        }
        return tts
    }

    private fun startPlayback() {
        singleSpeak?.cancel()
        singleSpeak = null
        notificationVisible = true
        requestNotificationPermissionIfNeeded()
        updatePlaybackButtons(playing = true)
        playback = viewLifecycleOwner.lifecycleScope.launch {
            try {
                playWords()
            } finally {
                if (isActive) {
                    updatePlaybackButtons(playing = false)
                    if (notificationVisible) updateNotification(playing = false)
                }
            }
        }
        updateNotification(playing = true)
    }

    private fun pausePlayback() {
        singleSpeak?.cancel()
        singleSpeak = null
        playback?.cancel()
        playback = null
        speech?.stop()
        updatePlaybackButtons(playing = false)
        if (notificationVisible) updateNotification(playing = false)
    }

    private fun createNotificationChannel() {
        val manager = requireContext().getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.nav_word_listening),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    private fun registerNotificationActionReceiver() {
        if (notificationReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_PLAY)
            addAction(ACTION_PAUSE)
        }
        ContextCompat.registerReceiver(
            requireContext().applicationContext,
            notificationActionReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        notificationReceiverRegistered = true
    }

    private fun unregisterNotificationActionReceiver() {
        if (!notificationReceiverRegistered) return
        requireContext().applicationContext.unregisterReceiver(notificationActionReceiver)
        notificationReceiverRegistered = false
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun updateNotification(playing: Boolean) {
        val appContext = context?.applicationContext ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val contentIntent = PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val actionIntent = PendingIntent.getBroadcast(
            appContext,
            1,
            Intent(if (playing) ACTION_PAUSE else ACTION_PLAY).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.play_sound)
            .setContentTitle(words?.current?.russian ?: getString(R.string.nav_word_listening))
            .setContentText(words?.current?.english.orEmpty())
            .setContentIntent(contentIntent)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(
                if (playing) R.drawable.btn_pause else R.drawable.btn_play,
                getString(if (playing) R.string.word_listening_pause else R.string.word_listening_play),
                actionIntent
            )
            .build()
        NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, notification)
    }

    private fun cancelPlaybackNotification() {
        notificationVisible = false
        val appContext = context?.applicationContext ?: return
        NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID)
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

        val tts = ensureSpeechReady() ?: return

        while (true) {
            val word = queue.current ?: return
            for (language in LANGUAGES) {
                val text = if (language == RUSSIAN) word.russian else word.english
                when (tts.speak(text, language, playbackSpeed)) {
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
        val page = binding ?: return
        page.russianWord.text = word.russian
        page.partOfSpeech.text = word.partOfSpeech
        page.partOfSpeech.isGone = word.partOfSpeech.isBlank()
        page.englishTranslation.text = word.english
        if (notificationVisible) updateNotification(isPlaying)
    }

    private fun showMessage(@StringRes message: Int) {
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val PLAYBACK_SPEED = "playbackSpeed"
        const val NOTIFICATION_CHANNEL_ID = "word_listening_playback"
        const val NOTIFICATION_ID = 1001
        const val ACTION_PLAY = "com.newpos.wordcard.action.LISTENING_PLAY"
        const val ACTION_PAUSE = "com.newpos.wordcard.action.LISTENING_PAUSE"
        val RUSSIAN: Locale = Locale.forLanguageTag("ru")
        val LANGUAGES = listOf(RUSSIAN, Locale.ENGLISH, RUSSIAN, Locale.ENGLISH)
    }
}
