package io.opensky.android.rag

import io.opensky.android.core.AppIndex
import io.opensky.android.core.IndexedApp
import io.opensky.android.voice.VoiceActivityDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RagAndAppIndexAndVoiceTest {
    @Test
    fun ragBm25SupportsUnicodePrefixConsistencyAndChunking() {
        val docs = listOf(
            RagBm25Engine.buildChunk(1, "Endpoints", "Production API endpoints live at api.opensky.dev"),
            RagBm25Engine.buildChunk(2, "Hindi Note", "मेरा लॉकर कोड 4821 है"),
            RagBm25Engine.buildChunk(3, "Chinese Note", "会议室密码是天狼星"),
            RagBm25Engine.buildChunk(4, "Misc", "Grocery list: apples, bread, coffee")
        )

        // Prefix match (`endpoint` -> `endpoints`) retrieves top hit with valid positive IDF
        val enHits = RagBm25Engine.search(docs, "endpoint")
        assertEquals(1, enHits.size)
        assertEquals("Endpoints", enHits[0].source)
        assertTrue(enHits[0].score > 0.0)

        // Unicode Hindi & Chinese queries match cleanly (fixed v0.4.0 ASCII-only bug)
        val hiHits = RagBm25Engine.search(docs, "लॉकर कोड")
        assertEquals(1, hiHits.size)
        assertEquals("Hindi Note", hiHits[0].source)

        val zhHits = RagBm25Engine.search(docs, "会议室密码")
        assertEquals(1, zhHits.size)
        assertEquals("Chinese Note", zhHits[0].source)

        // Chunk splitter creates overlapping chunks
        val longText = (1..30).joinToString("\n") { "Paragraph $it has enough content to trigger overlapping chunk boundaries." }
        val chunks = RagBm25Engine.splitIntoChunks(longText)
        assertTrue(chunks.size >= 4)
        assertTrue(chunks.all { it.length <= RagBm25Engine.CHUNK_SIZE })
    }

    @Test
    fun appIndexRanksExactAndWordBoundaryMatchesAboveArbitrarySubstrings() {
        val index = AppIndex(
            listOf(
                IndexedApp("Snapchat", "snapchat", "com.snapchat.android", "com.snapchat.android", listOf("com", "snapchat", "android")),
                IndexedApp("ChatGPT", "chatgpt", "com.openai.chatgpt", "com.openai.chatgpt", listOf("com", "openai", "chatgpt")),
                IndexedApp("Google Play Games", "google play games", "com.google.android.play.games", "com.google.android.play.games", listOf("com", "google", "android", "play", "games")),
                IndexedApp("Play Store", "play store", "com.android.vending", "com.android.vending", listOf("com", "android", "vending")),
                IndexedApp("Chrome", "chrome", "com.android.chrome", "com.android.chrome", listOf("com", "android", "chrome"))
            )
        )

        assertEquals("com.openai.chatgpt", index.resolve("chat")?.packageName)
        assertEquals("com.android.vending", index.resolve("play")?.packageName)
        assertEquals("com.android.chrome", index.resolve("browser")?.packageName)
    }

    @Test
    fun voiceActivityDetectorMeasuresLoudnessDampsEchoAndWritesValidWav() {
        val silence = ByteArray(640)
        assertFalse(VoiceActivityDetector.isLoud(silence))
        assertEquals(0f, VoiceActivityDetector.normalizedLevel(silence), 0.001f)

        val loud = ByteArray(640)
        for (i in 0 until loud.size step 2) {
            val sample = 4000
            loud[i] = (sample and 0xFF).toByte()
            loud[i + 1] = ((sample ushr 8) and 0xFF).toByte()
        }
        assertTrue(VoiceActivityDetector.isLoud(loud))
        assertEquals(4000, VoiceActivityDetector.peakAbs(loud))

        val damped = ByteArray(640)
        VoiceActivityDetector.dampInPlace(loud, loud.size, damped, shiftBits = 3)
        assertEquals(500, VoiceActivityDetector.peakAbs(damped))

        val wav = VoiceActivityDetector.encodeWav(loud, 16000)
        assertEquals(44 + loud.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    }
}
