package com.nanovoice.app.keyboard.dict

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.nanovoice.app.asr.VocabReplacementEntry
import com.nanovoice.app.asr.VocabularyReplacer
import com.nanovoice.app.keyboard.snippets.SnippetEngine
import com.nanovoice.app.keyboard.snippets.SnippetEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Self-improving on-device SQLite language model persisting:
 * - User unigram frequencies, recency timestamps, and explicit autocorrect protection flags
 * - User bigram (`prev_word -> next_word`) transition counts & recency timestamps
 * - Blocked/forgotten words removed by long-pressing a prediction chip
 * - Personal ASR pronunciation/vocabulary replacement rules (`vocab_replacements`)
 * - Prefix-triggered text snippets (`snippets`)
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
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vocab_replacements (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                spoken TEXT NOT NULL COLLATE NOCASE UNIQUE,
                replacement TEXT NOT NULL,
                is_default INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS snippets (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                trigger TEXT NOT NULL COLLATE NOCASE UNIQUE,
                expansion TEXT NOT NULL,
                updated_ms INTEGER NOT NULL DEFAULT 0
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

    // -------------------------------------------------------------------------
    // Personal Vocabulary / Pronunciation Replacements
    // -------------------------------------------------------------------------

    suspend fun loadVocabReplacements(): List<VocabReplacementEntry> = withContext(Dispatchers.IO) {
        try {
            val db = writableDatabase
            ensureVocabDefaultsSeededLocked(db)
            queryVocabReplacementsLocked(db)
        } catch (_: Exception) {
            VocabularyReplacer.DEFAULT_ENTRIES
        }
    }

    suspend fun upsertVocabReplacement(
        spoken: String,
        replacement: String,
        editingId: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<VocabReplacementEntry> = withContext(Dispatchers.IO) {
        val normSpoken = VocabularyReplacer.normalizeSpokenKey(spoken)
        val cleanReplacement = replacement.trim()
        if (normSpoken.isEmpty() || cleanReplacement.isEmpty()) {
            return@withContext loadVocabReplacements()
        }
        try {
            val db = writableDatabase
            ensureVocabDefaultsSeededLocked(db)
            db.beginTransaction()
            try {
                if (editingId != null && editingId > 0L) {
                    // Remove any colliding spoken key owned by another row before updating
                    db.delete(
                        "vocab_replacements",
                        "spoken = ? COLLATE NOCASE AND id != ?",
                        arrayOf(normSpoken, editingId.toString())
                    )
                    val cv = ContentValues().apply {
                        put("spoken", normSpoken)
                        put("replacement", cleanReplacement)
                        put("is_default", 0)
                        put("updated_ms", nowMs)
                    }
                    val updated = db.update("vocab_replacements", cv, "id = ?", arrayOf(editingId.toString()))
                    if (updated <= 0) {
                        db.insertWithOnConflict("vocab_replacements", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                } else {
                    val cv = ContentValues().apply {
                        put("spoken", normSpoken)
                        put("replacement", cleanReplacement)
                        put("is_default", 0)
                        put("updated_ms", nowMs)
                    }
                    db.insertWithOnConflict("vocab_replacements", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            queryVocabReplacementsLocked(db)
        } catch (_: Exception) {
            loadVocabReplacements()
        }
    }

    suspend fun deleteVocabReplacement(id: Long): List<VocabReplacementEntry> = withContext(Dispatchers.IO) {
        try {
            val db = writableDatabase
            db.delete("vocab_replacements", "id = ?", arrayOf(id.toString()))
            queryVocabReplacementsLocked(db)
        } catch (_: Exception) {
            loadVocabReplacements()
        }
    }

    suspend fun resetDefaultVocabReplacements(
        nowMs: Long = System.currentTimeMillis()
    ): List<VocabReplacementEntry> = withContext(Dispatchers.IO) {
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (entry in VocabularyReplacer.DEFAULT_ENTRIES) {
                    val cv = ContentValues().apply {
                        put("spoken", VocabularyReplacer.normalizeSpokenKey(entry.spoken))
                        put("replacement", entry.replacement)
                        put("is_default", 1)
                        put("updated_ms", nowMs)
                    }
                    db.insertWithOnConflict("vocab_replacements", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
                setMetaLocked(db, META_VOCAB_SEEDED, "1")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            queryVocabReplacementsLocked(db)
        } catch (_: Exception) {
            loadVocabReplacements()
        }
    }

    private fun ensureVocabDefaultsSeededLocked(db: SQLiteDatabase) {
        if (getMetaLocked(db, META_VOCAB_SEEDED) == "1") return
        val nowMs = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (entry in VocabularyReplacer.DEFAULT_ENTRIES) {
                val cv = ContentValues().apply {
                    put("spoken", VocabularyReplacer.normalizeSpokenKey(entry.spoken))
                    put("replacement", entry.replacement)
                    put("is_default", 1)
                    put("updated_ms", nowMs)
                }
                db.insertWithOnConflict("vocab_replacements", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            setMetaLocked(db, META_VOCAB_SEEDED, "1")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun queryVocabReplacementsLocked(db: SQLiteDatabase): List<VocabReplacementEntry> {
        val out = ArrayList<VocabReplacementEntry>()
        db.rawQuery(
            "SELECT id, spoken, replacement, is_default, updated_ms FROM vocab_replacements ORDER BY is_default ASC, updated_ms DESC, spoken ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    VocabReplacementEntry(
                        id = c.getLong(0),
                        spoken = c.getString(1),
                        replacement = c.getString(2),
                        isDefault = c.getInt(3) != 0,
                        updatedMs = c.getLong(4)
                    )
                )
            }
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Prefix-Triggered Text Snippets
    // -------------------------------------------------------------------------

    suspend fun loadSnippets(): List<SnippetEntry> = withContext(Dispatchers.IO) {
        try {
            val db = writableDatabase
            ensureSnippetDefaultsSeededLocked(db)
            querySnippetsLocked(db)
        } catch (_: Exception) {
            SnippetEngine.DEFAULT_SNIPPETS
        }
    }

    suspend fun upsertSnippet(
        trigger: String,
        expansion: String,
        editingId: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): List<SnippetEntry> = withContext(Dispatchers.IO) {
        val normTrigger = SnippetEngine.normalizeTrigger(trigger)
        val cleanExpansion = expansion.trim().take(SnippetEngine.MAX_EXPANSION_LENGTH)
        if (normTrigger.isEmpty() || cleanExpansion.isEmpty()) {
            return@withContext loadSnippets()
        }
        try {
            val db = writableDatabase
            ensureSnippetDefaultsSeededLocked(db)
            db.beginTransaction()
            try {
                if (editingId != null && editingId > 0L) {
                    db.delete(
                        "snippets",
                        "trigger = ? COLLATE NOCASE AND id != ?",
                        arrayOf(normTrigger, editingId.toString())
                    )
                    val cv = ContentValues().apply {
                        put("trigger", normTrigger)
                        put("expansion", cleanExpansion)
                        put("updated_ms", nowMs)
                    }
                    val updated = db.update("snippets", cv, "id = ?", arrayOf(editingId.toString()))
                    if (updated <= 0) {
                        db.insertWithOnConflict("snippets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                } else {
                    val cv = ContentValues().apply {
                        put("trigger", normTrigger)
                        put("expansion", cleanExpansion)
                        put("updated_ms", nowMs)
                    }
                    db.insertWithOnConflict("snippets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            querySnippetsLocked(db)
        } catch (_: Exception) {
            loadSnippets()
        }
    }

    suspend fun deleteSnippet(id: Long): List<SnippetEntry> = withContext(Dispatchers.IO) {
        try {
            val db = writableDatabase
            db.delete("snippets", "id = ?", arrayOf(id.toString()))
            querySnippetsLocked(db)
        } catch (_: Exception) {
            loadSnippets()
        }
    }

    private fun ensureSnippetDefaultsSeededLocked(db: SQLiteDatabase) {
        if (getMetaLocked(db, META_SNIPPETS_SEEDED) == "1") return
        val nowMs = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (entry in SnippetEngine.DEFAULT_SNIPPETS) {
                val cv = ContentValues().apply {
                    put("trigger", SnippetEngine.normalizeTrigger(entry.trigger))
                    put("expansion", entry.expansion)
                    put("updated_ms", nowMs)
                }
                db.insertWithOnConflict("snippets", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            setMetaLocked(db, META_SNIPPETS_SEEDED, "1")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun querySnippetsLocked(db: SQLiteDatabase): List<SnippetEntry> {
        val out = ArrayList<SnippetEntry>()
        db.rawQuery(
            "SELECT id, trigger, expansion, updated_ms FROM snippets ORDER BY updated_ms DESC, trigger ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SnippetEntry(
                        id = c.getLong(0),
                        trigger = c.getString(1),
                        expansion = c.getString(2),
                        updatedMs = c.getLong(3)
                    )
                )
            }
        }
        return out
    }

    private fun getMetaLocked(db: SQLiteDatabase, key: String): String? {
        db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun setMetaLocked(db: SQLiteDatabase, key: String, value: String) {
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        db.insertWithOnConflict("meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    companion object {
        private const val DB_NAME = "nanovoice_lm.db"
        private const val DB_VERSION = 3
        private const val META_VOCAB_SEEDED = "vocab_defaults_seeded"
        private const val META_SNIPPETS_SEEDED = "snippets_defaults_seeded"
    }
}
