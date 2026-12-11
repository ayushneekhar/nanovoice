package com.nanovoice.app.keyboard.dict

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Self-improving on-device SQLite language model persisting:
 * - User unigram frequencies, recency timestamps, and explicit autocorrect protection flags
 * - User bigram (`prev_word -> next_word`) transition counts & recency timestamps
 * - Blocked/forgotten words removed by long-pressing a prediction chip
 */
class PersonalLanguageModelDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS unigrams (
                word TEXT PRIMARY KEY,
                count INTEGER NOT NULL,
                last_used_ms INTEGER NOT NULL,
                protected INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bigrams (
                prev_word TEXT NOT NULL,
                next_word TEXT NOT NULL,
                count INTEGER NOT NULL,
                last_used_ms INTEGER NOT NULL,
                PRIMARY KEY (prev_word, next_word)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_bigrams_prev ON bigrams(prev_word, count DESC)"
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS blocked_words (
                word TEXT PRIMARY KEY
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            // Purge non-explicitly-protected typos that may have been learned during v2.2.0
            // when AAPT2 stripped .gz from dictionary assets and autocorrect could not run.
            db.execSQL("DELETE FROM unigrams WHERE protected = 0 AND count <= 2")
        }
    }

    suspend fun loadInto(engine: DictionaryEngine) = withContext(Dispatchers.IO) {
        try {
            val db = readableDatabase
            val words = HashMap<String, PersonalWordStat>()
            db.rawQuery("SELECT word, count, last_used_ms, protected FROM unigrams", null).use { c ->
                while (c.moveToNext()) {
                    val w = c.getString(0)
                    val cnt = c.getInt(1)
                    val ts = c.getLong(2)
                    val prot = c.getInt(3) != 0
                    words[w] = PersonalWordStat(cnt, ts, prot)
                }
            }

            val bigrams = HashMap<String, MutableMap<String, PersonalBigramStat>>()
            db.rawQuery("SELECT prev_word, next_word, count, last_used_ms FROM bigrams", null).use { c ->
                while (c.moveToNext()) {
                    val prev = c.getString(0)
                    val next = c.getString(1)
                    val cnt = c.getInt(2)
                    val ts = c.getLong(3)
                    bigrams.getOrPut(prev) { HashMap() }[next] = PersonalBigramStat(cnt, ts)
                }
            }

            val blocked = HashSet<String>()
            db.rawQuery("SELECT word FROM blocked_words", null).use { c ->
                while (c.moveToNext()) {
                    blocked.add(c.getString(0))
                }
            }

            engine.loadPersonalData(words, bigrams, blocked)
        } catch (_: Exception) {
        }
    }

    suspend fun recordWord(
        word: String,
        previousWord: String?,
        nowMs: Long = System.currentTimeMillis(),
        explicitlyProtected: Boolean = false,
        prevPrevWord: String? = null
    ) = withContext(Dispatchers.IO) {
        val cleaned = DictionaryEngine.normalizeToken(word)
        val learnAsUnigram = DictionaryEngine.isLearnableToken(cleaned) ||
            (explicitlyProtected && DictionaryEngine.isExplicitlyProtectableToken(cleaned))
        val learnAsBigramTarget = DictionaryEngine.isLearnableBigramTarget(cleaned)
        if (!learnAsUnigram && !learnAsBigramTarget) return@withContext
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                if (learnAsUnigram) {
                    db.delete("blocked_words", "word = ?", arrayOf(cleaned))
                    val protFlag = if (explicitlyProtected) 1 else 0
                    db.execSQL(
                        """
                        INSERT INTO unigrams(word, count, last_used_ms, protected)
                        VALUES (?, 1, ?, ?)
                        ON CONFLICT(word) DO UPDATE SET
                            count = count + 1,
                            last_used_ms = excluded.last_used_ms,
                            protected = MAX(protected, excluded.protected)
                        """.trimIndent(),
                        arrayOf<Any>(cleaned, nowMs, protFlag)
                    )
                }

                if (learnAsBigramTarget && !DictionaryEngine.isStructuredPersonalToken(cleaned)) {
                    val prev = previousWord?.let { DictionaryEngine.normalizeToken(it) }
                    if (!prev.isNullOrEmpty() && DictionaryEngine.isBigramContextToken(prev)) {
                        upsertBigram(db, prev, cleaned, nowMs)

                        val prevPrev = prevPrevWord?.let { DictionaryEngine.normalizeToken(it) }
                        if (!prevPrev.isNullOrEmpty() && DictionaryEngine.isBigramContextToken(prevPrev)) {
                            upsertBigram(db, DictionaryEngine.trigramKey(prevPrev, prev), cleaned, nowMs)
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (_: Exception) {
        }
    }

    private fun upsertBigram(db: SQLiteDatabase, prevKey: String, nextWord: String, nowMs: Long) {
        db.execSQL(
            """
            INSERT INTO bigrams(prev_word, next_word, count, last_used_ms)
            VALUES (?, ?, 1, ?)
            ON CONFLICT(prev_word, next_word) DO UPDATE SET
                count = count + 1,
                last_used_ms = excluded.last_used_ms
            """.trimIndent(),
            arrayOf<Any>(prevKey, nextWord, nowMs)
        )
    }

    suspend fun protectWord(
        word: String,
        nowMs: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        val cleaned = DictionaryEngine.normalizeToken(word)
        if (cleaned.isEmpty() || !DictionaryEngine.isExplicitlyProtectableToken(cleaned)) return@withContext
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("blocked_words", "word = ?", arrayOf(cleaned))
                db.execSQL(
                    """
                    INSERT INTO unigrams(word, count, last_used_ms, protected)
                    VALUES (?, 2, ?, 1)
                    ON CONFLICT(word) DO UPDATE SET
                        count = MAX(2, count + 1),
                        last_used_ms = excluded.last_used_ms,
                        protected = 1
                    """.trimIndent(),
                    arrayOf<Any>(cleaned, nowMs)
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (_: Exception) {
        }
    }

    suspend fun forgetWord(word: String) = withContext(Dispatchers.IO) {
        val cleaned = DictionaryEngine.normalizeToken(word)
        if (cleaned.isEmpty()) return@withContext
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("unigrams", "word = ?", arrayOf(cleaned))
                val sep = DictionaryEngine.TRIGRAM_SEP
                db.delete(
                    "bigrams",
                    "prev_word = ? OR next_word = ? OR prev_word LIKE ? OR prev_word LIKE ?",
                    arrayOf(cleaned, cleaned, "$cleaned$sep%", "%$sep$cleaned")
                )
                val cv = ContentValues().apply { put("word", cleaned) }
                db.insertWithOnConflict("blocked_words", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (_: Exception) {
        }
    }

    suspend fun clearAll(engine: DictionaryEngine) = withContext(Dispatchers.IO) {
        engine.clearPersonalDictionary()
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("unigrams", null, null)
                db.delete("bigrams", null, null)
                db.delete("blocked_words", null, null)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val DB_NAME = "nanovoice_lm.db"
        private const val DB_VERSION = 2
    }
}
