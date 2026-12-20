package io.opensky.android.rag

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.Normalizer
import kotlin.math.ln

/**
 * Pure-Kotlin Unicode BM25 + chunking engine (100% JVM unit-testable).
 * Fixes v0.4.0 bugs:
 * - Consistent df & tf matching (both support exact + 4-char prefix match, iterates over distinct query terms).
 * - Full Unicode tokenization (`\p{L}\p{N}`) supporting Hindi, CJK, Arabic, European scripts, etc.
 */
object RagBm25Engine {
    const val CHUNK_SIZE = 450
    const val CHUNK_OVERLAP = 80
    const val MAX_IMPORT_BYTES = 2 * 1024 * 1024 // 2 MB guard against OOM

    // Include \p{M} (combining marks) so Hindi/Indic/Arabic/accented scripts are never split mid-word
    private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val ASCII_ONLY = Regex("^[a-z0-9\\s]+$")

    private val STOPWORDS = setOf(
        "the", "is", "at", "which", "on", "a", "an", "and", "or", "of", "to", "in",
        "for", "with", "that", "this", "it", "be", "as", "by", "from", "are", "was",
        "were", "my", "me", "i", "you", "your", "what", "when", "where", "how", "can"
    )

    data class RagHit(
        val id: Long,
        val source: String,
        val content: String,
        val score: Double
    )

    data class DocumentSummary(
        val source: String,
        val chunkCount: Int
    )

    data class IndexedChunk(
        val id: Long,
        val source: String,
        val sourceLower: String,
        val content: String,
        val contentLower: String,
        val tokens: List<String>,
        val tokenSet: Set<String>,
        val tfMap: Map<String, Int> = emptyMap()
    )

    private fun isUnspacedScriptChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || // CJK Unified Ideographs
            code in 0x3040..0x30FF ||    // Hiragana & Katakana
            code in 0x0E00..0x0E7F       // Thai
    }

    fun tokenize(text: String): List<String> {
        val lower = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()
        val raw = TOKEN_SPLIT_REGEX.split(lower)
        val out = ArrayList<String>(raw.size)
        for (tok in raw) {
            if (tok.isEmpty()) continue
            val isNonLatin = tok.any { it.code > 127 }
            if ((tok.length >= 2 || isNonLatin) && tok !in STOPWORDS) {
                out.add(tok)
                if (tok.length > 2 && tok.any { isUnspacedScriptChar(it) }) {
                    for (i in 0 until tok.length - 1) {
                        if (isUnspacedScriptChar(tok[i]) || isUnspacedScriptChar(tok[i + 1])) {
                            out.add(tok.substring(i, i + 2))
                        }
                    }
                }
            }
        }
        return out
    }

    fun buildChunk(id: Long, source: String, content: String): IndexedChunk {
        val srcLower = Normalizer.normalize(source, Normalizer.Form.NFC).lowercase()
        val contentLower = Normalizer.normalize(content, Normalizer.Form.NFC).lowercase()
        val tokens = tokenize("$srcLower $contentLower")
        val tf = HashMap<String, Int>(tokens.size)
        for (t in tokens) tf[t] = (tf[t] ?: 0) + 1
        return IndexedChunk(
            id = id,
            source = source,
            sourceLower = srcLower,
            content = content,
            contentLower = contentLower,
            tokens = tokens,
            tokenSet = tf.keys,
            tfMap = tf
        )
    }

    fun splitIntoChunks(text: String): List<String> {
        val cleaned = text.replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) return emptyList()
        if (cleaned.length <= CHUNK_SIZE) return listOf(cleaned)
        val result = ArrayList<String>()
        var start = 0
        while (start < cleaned.length) {
            val hardEnd = (start + CHUNK_SIZE).coerceAtMost(cleaned.length)
            var end = hardEnd
            if (hardEnd < cleaned.length) {
                val breakIdx = cleaned.lastIndexOf('\n', hardEnd).takeIf { it > start + CHUNK_SIZE / 2 }
                    ?: cleaned.lastIndexOf(". ", hardEnd).takeIf { it > start + CHUNK_SIZE / 2 }?.plus(1)
                    ?: cleaned.lastIndexOf(' ', hardEnd).takeIf { it > start + CHUNK_SIZE / 2 }
                if (breakIdx != null) end = breakIdx
            }
            val piece = cleaned.substring(start, end).trim()
            if (piece.isNotEmpty()) result.add(piece)
            if (end >= cleaned.length) break
            start = (end - CHUNK_OVERLAP).coerceAtLeast(start + 1)
        }
        return result
    }

    private fun tokenMatches(docToken: String, queryToken: String): Boolean =
        docToken == queryToken || (queryToken.length >= 4 && docToken.startsWith(queryToken))

    fun search(docs: List<IndexedChunk>, query: String, topK: Int = 4): List<RagHit> {
        val qLower = Normalizer.normalize(query.trim(), Normalizer.Form.NFC).lowercase()
        val qTokens = tokenize(qLower).distinct()
        if (qTokens.isEmpty() || docs.isEmpty()) return emptyList()

        val nDocs = docs.size.toDouble()
        var totalTokens = 0
        for (d in docs) totalTokens += d.tokens.size
        val avgLen = (totalTokens.toDouble().coerceAtLeast(1.0)) / nDocs

        val df = HashMap<String, Int>(qTokens.size)
        for (qt in qTokens) {
            var count = 0
            for (d in docs) {
                if (qt in d.tokenSet || (qt.length >= 4 && d.tokenSet.any { it.startsWith(qt) })) {
                    count++
                }
            }
            df[qt] = count
        }

        val phraseRegex = if (qLower.length >= 4 && ASCII_ONLY.matches(qLower)) {
            Regex("(?<![a-z0-9])${Regex.escape(qLower)}(?![a-z0-9])")
        } else null

        val k1 = 1.5
        val b = 0.75
        val hits = ArrayList<RagHit>()

        for (doc in docs) {
            if (doc.tokens.isEmpty()) continue
            val dl = doc.tokens.size.toDouble()
            var score = 0.0

            for (qt in qTokens) {
                var tf = doc.tfMap[qt] ?: 0
                if (qt.length >= 4) {
                    for ((t, c) in doc.tfMap) {
                        if (t != qt && t.startsWith(qt)) tf += c
                    }
                } else if (doc.tfMap.isEmpty()) {
                    for (t in doc.tokens) {
                        if (tokenMatches(t, qt)) tf++
                    }
                }
                if (tf > 0) {
                    val docFreq = (df[qt] ?: 1).toDouble()
                    val idf = ln((nDocs - docFreq + 0.5) / (docFreq + 0.5) + 1.0)
                    score += idf * ((tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * (dl / avgLen))))
                }
            }

            if (qLower.length >= 4) {
                val exactHit = if (phraseRegex != null) phraseRegex.containsMatchIn(doc.contentLower)
                else doc.contentLower.contains(qLower)
                if (exactHit) score += 3.0
            }
            if (qLower.length >= 3 && doc.sourceLower.contains(qLower)) score += 1.5

            if (score > 0.0) {
                hits.add(RagHit(doc.id, doc.source, doc.content, score))
            }
        }

        return hits.sortedByDescending { it.score }.take(topK.coerceIn(1, 10))
    }
}

/**
 * Thread-safe singleton on-device SQLite WAL RAG store with race-free cache synchronization,
 * per-document listing/deletion, and sub-millisecond Unicode BM25 search.
 */
class LocalRagStore private constructor(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    companion object {
        private const val DB_NAME = "opensky_rag.db"
        private const val DB_VERSION = 1
        private const val TABLE = "chunks"

        @Volatile
        private var instance: LocalRagStore? = null

        fun getInstance(context: Context): LocalRagStore {
            return instance ?: synchronized(this) {
                instance ?: LocalRagStore(context.applicationContext).also { instance = it }
            }
        }
    }

    private val cacheLock = Any()

    @Volatile
    private var cachedChunks: List<RagBm25Engine.IndexedChunk>? = null

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source TEXT NOT NULL,
                content TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        onCreate(db)
    }

    private fun getOrLoadCacheLocked(): List<RagBm25Engine.IndexedChunk> {
        cachedChunks?.let { return it }
        val loaded = ArrayList<RagBm25Engine.IndexedChunk>()
        readableDatabase.rawQuery("SELECT id, source, content FROM $TABLE", null).use { c ->
            while (c.moveToNext()) {
                loaded.add(RagBm25Engine.buildChunk(c.getLong(0), c.getString(1), c.getString(2)))
            }
        }
        cachedChunks = loaded
        return loaded
    }

    private fun getOrLoadCache(): List<RagBm25Engine.IndexedChunk> {
        cachedChunks?.let { return it }
        synchronized(cacheLock) {
            return getOrLoadCacheLocked()
        }
    }

    fun addDocument(source: String, rawText: String): Int {
        val chunks = RagBm25Engine.splitIntoChunks(rawText)
        if (chunks.isEmpty()) return 0
        val safeSource = source.trim().ifEmpty { "Note" }.take(120)
        val now = System.currentTimeMillis()

        // Serialize DB transaction and cache update under cacheLock so concurrent search/clear
        // can NEVER duplicate or resurrect chunks.
        synchronized(cacheLock) {
            val db = writableDatabase
            val inserted = ArrayList<RagBm25Engine.IndexedChunk>(chunks.size)
            db.beginTransaction()
            try {
                for (chunk in chunks) {
                    val cv = ContentValues().apply {
                        put("source", safeSource)
                        put("content", chunk)
                        put("created_at", now)
                    }
                    val rowId = db.insert(TABLE, null, cv)
                    if (rowId != -1L) {
                        inserted.add(RagBm25Engine.buildChunk(rowId, safeSource, chunk))
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            val existing = cachedChunks
            if (existing != null) {
                cachedChunks = existing + inserted
            }
            return inserted.size
        }
    }

    fun search(query: String, topK: Int = 4): List<RagBm25Engine.RagHit> {
        val docs = getOrLoadCache()
        return RagBm25Engine.search(docs, query, topK)
    }

    fun listDocuments(): List<RagBm25Engine.DocumentSummary> {
        val docs = getOrLoadCache()
        return docs.groupingBy { it.source }.eachCount()
            .entries
            .sortedBy { it.key.lowercase() }
            .map { RagBm25Engine.DocumentSummary(it.key, it.value) }
    }

    fun deleteDocument(source: String): Int {
        synchronized(cacheLock) {
            val deleted = writableDatabase.delete(TABLE, "source = ?", arrayOf(source))
            cachedChunks = cachedChunks?.filterNot { it.source == source }
            return deleted
        }
    }

    fun countChunks(): Int {
        cachedChunks?.let { return it.size }
        synchronized(cacheLock) {
            cachedChunks?.let { return it.size }
            readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c ->
                return if (c.moveToFirst()) c.getInt(0) else 0
            }
        }
    }

    fun clearAll() {
        synchronized(cacheLock) {
            writableDatabase.delete(TABLE, null, null)
            cachedChunks = emptyList()
        }
    }
}
