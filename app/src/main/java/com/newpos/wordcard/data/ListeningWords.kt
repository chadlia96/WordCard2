package com.newpos.wordcard.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.util.Collections
import kotlin.random.Random

internal data class ListeningWord(val russian: String, val english: String)

internal fun readListeningQueue(context: Context): ListeningQueue {
    val reviewed = mutableListOf<ListeningWord>()
    val unreviewed = mutableListOf<ListeningWord>()
    val seen = mutableSetOf<ListeningWord>()
    val path = context.getDatabasePath(AnkiDatabase.FILE_NAME).path

    // The default corruption handler can delete the database file.
    SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY) {
        Log.e("ListeningWords", "Cannot read the vocabulary database: database is corrupt")
    }.use { database ->
        database.rawQuery(
            """
            SELECT word, english_translation, last_reviewed_at
            FROM anki_cards
            ORDER BY last_reviewed_at DESC, id
            """.trimIndent(),
            null
        ).use { rows ->
            while (rows.moveToNext()) {
                val word = ListeningWord(rows.getString(0).orEmpty().trim(), rows.getString(1).orEmpty().trim())
                if (word.russian.isBlank() || word.english.isBlank() || !seen.add(word)) continue
                if (rows.isNull(2)) unreviewed.add(word) else reviewed.add(word)
            }
        }
    }

    val recentCount = minOf(20, (reviewed.size + 1) / 2)
    return ListeningQueue(recent = reviewed.take(recentCount), remaining = if (reviewed.isEmpty()) {
        unreviewed
    } else {
        reviewed.drop(recentCount)
    })
}

internal class ListeningQueue(
    private val recent: List<ListeningWord>,
    private val remaining: List<ListeningWord>
) {
    private var round = nextRound()
    private var index = 0

    val current: ListeningWord?
        get() = round.getOrNull(index)

    fun advance() {
        val previous = current ?: return
        index++
        if (index == round.size) {
            round = nextRound(previous)
            index = 0
        }
    }

    private fun nextRound(previous: ListeningWord? = null): List<ListeningWord> {
        val words = recent.shuffled().toMutableList()
        words.addAll(remaining.shuffled())
        // If both groups contain words, the last and first words are already in different groups.
        if (words.size > 1 && words.first() == previous) {
            Collections.swap(words, 0, Random.nextInt(1, words.size))
        }
        return words
    }
}
