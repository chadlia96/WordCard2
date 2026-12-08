package com.newpos.wordcard.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.Collections
import kotlin.random.Random

@Entity(tableName = "listening_words")
data class ListeningWordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val word: String,
    val english: String,
    @ColumnInfo(name = "part_of_speech") val partOfSpeech: String
)

internal data class ListeningWord(
    val russian: String,
    val english: String,
    val partOfSpeech: String
)

internal fun readListeningQueue(context: Context): ListeningQueue {
    val words = mutableListOf<ListeningWord>()
    val seen = mutableSetOf<ListeningWord>()
    val path = context.getDatabasePath(AnkiDatabase.FILE_NAME).path

    // The default corruption handler can delete the database file.
    SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY) {
        Log.e("ListeningWords", "Cannot read the vocabulary database: database is corrupt")
    }.use { database ->
        database.rawQuery(
            """
            SELECT word, english, part_of_speech
            FROM listening_words
            ORDER BY id
            """.trimIndent(),
            null
        ).use { rows ->
            while (rows.moveToNext()) {
                val word = ListeningWord(
                    russian = rows.getString(0).orEmpty().trim(),
                    english = rows.getString(1).orEmpty().trim(),
                    partOfSpeech = rows.getString(2).orEmpty().trim()
                )
                if (word.russian.isBlank() || word.english.isBlank() || !seen.add(word)) continue
                words.add(word)
            }
        }
    }

    return ListeningQueue(words)
}

internal class ListeningQueue(
    private val words: List<ListeningWord>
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
        val shuffled = words.shuffled().toMutableList()
        if (shuffled.size > 1 && shuffled.first() == previous) {
            Collections.swap(shuffled, 0, Random.nextInt(1, shuffled.size))
        }
        return shuffled
    }
}
