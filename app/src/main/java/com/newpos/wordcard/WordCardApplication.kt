package com.newpos.wordcard

import android.app.Application
import android.util.Log
import com.newpos.wordcard.data.AnkiDatabase
import com.newpos.wordcard.utils.TtsUtils
import com.tencent.mmkv.MMKV
import java.util.Locale
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred

class WordCardApplication : Application() {
    private val vocabularyInitialized = CompletableDeferred<Unit>()

    internal suspend fun awaitVocabularyInitialization() = vocabularyInitialized.await()

    override fun onCreate() {
        super.onCreate()
        MMKV.initialize(this)
        thread(name = "database-initialization") {
            try {
                val database = AnkiDatabase.open(this)
                try {
                    // Room 延迟打开数据库；此处触发建库及同步的词库初始化回调。
                    database.openHelper.writableDatabase
                } finally {
                    database.close()
                }
            } catch (error: Exception) {
                // 建库事务失败会回滚，下次打开数据库时重新尝试。
                Log.e("DatabaseInitialization", "Database initialization failed", error)
            } finally {
                vocabularyInitialized.complete(Unit)
            }
        }
        TtsUtils.init(this,Locale.forLanguageTag("ru"))
    }
}
