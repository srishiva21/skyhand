package io.opensky.android.core

import io.opensky.android.commands.ActionStep
import io.opensky.android.commands.CommandParser
import io.opensky.android.commands.LanguagePhrases
import io.opensky.android.controls.ControlMap
import io.opensky.android.controls.CostClassifier
import io.opensky.android.controls.FrameDiffer
import io.opensky.android.controls.ScreenThumb
import io.opensky.android.rag.RagBm25Engine

/**
 * Phase 4 Built-In Latency Benchmark Harness (zero external deps, runs on any Android phone
 * or JVM test). Measures true p50 / p95 execution latency across Opensky's local hot paths.
 */
object LatencyBenchmark {
    data class Metric(
        val name: String,
        val iterations: Int,
        val p50Ms: Double,
        val p95Ms: Double
    )

    private fun measure(name: String, warmup: Int = 10, iterations: Int = 60, block: () -> Unit): Metric {
        repeat(warmup) { block() }
        val samples = DoubleArray(iterations)
        for (i in 0 until iterations) {
            val t0 = System.nanoTime()
            block()
            samples[i] = (System.nanoTime() - t0) / 1_000_000.0
        }
        samples.sort()
        val p50 = samples[(iterations * 0.50).toInt().coerceIn(0, iterations - 1)]
        val p95 = samples[(iterations * 0.95).toInt().coerceIn(0, iterations - 1)]
        return Metric(name, iterations, p50, p95)
    }

    fun runAll(accessibilityProbe: (() -> Unit)? = null): List<Metric> {
        val metrics = mutableListOf<Metric>()

        // 1. Local command parse
        metrics += measure("Local command parse") {
            CommandParser.parseLocal("Hey Skyhand, scroll down a little bit")
            CommandParser.parseLocal("set timer for 5 minutes")
            CommandParser.parseLocal("open calculator")
        }

        // 2. Multilingual quick phrase lookup
        metrics += measure("22-language phrase lookup") {
            LanguagePhrases.quickCommand("Desplázate hacia abajo")
            LanguagePhrases.quickCommand("नीचे स्क्रॉल करें")
            LanguagePhrases.quickCommand("向下滚动")
        }

        // 3. ControlMap redaction + 15-language CostClassifier
        val rawSnap = ControlMap.RawSnapshot(
            window = "com.shop@1",
            packageName = "com.shop",
            controls = List(40) { i ->
                ControlMap.RawControl(
                    id = "btn_$i",
                    role = "button",
                    name = if (i == 12) "Pay now" else if (i == 20) "sk-secret-token" else "Item $i",
                    x = (i % 5) * 180 + 10,
                    y = (i / 5) * 100 + 10,
                    width = 160,
                    height = 70
                )
            }
        )
        val bounds = ControlMap.Bounds(0, 0, 1000, 1000)
        val payStep = ActionStep("click", x = 450, y = 250)
        metrics += measure("ControlMap + CostClassifier (40 nodes)") {
            val items = ControlMap.buildControlMap(rawSnap, bounds)
            CostClassifier.classify(payStep, items.firstOrNull { it.name == "Pay now" }, "com.shop")
        }

        // 4. FrameDiffer visual patch check (96x192 luma)
        val thumbA = ScreenThumb(96, 192, ByteArray(96 * 192) { (it % 251).toByte() })
        val thumbB = ScreenThumb(96, 192, ByteArray(96 * 192) { (it % 251).toByte() })
        val patch = FrameDiffer.patchAroundPoint(500, 500)
        metrics += measure("FrameDiffer visual patch (96×192)") {
            FrameDiffer.patchMatches(thumbA, thumbB, patch)
        }

        // 5. Unicode BM25 RAG retrieval (100 chunks)
        val corpus = List(100) { i ->
            RagBm25Engine.buildChunk(
                i.toLong(),
                "Doc $i",
                "Project roadmap note $i covering latency budgets, endpoints, and locker code ${1000 + i}"
            )
        }
        metrics += measure("Unicode BM25 RAG (100 chunks)") {
            RagBm25Engine.search(corpus, "locker code endpoints", topK = 4)
        }

        // 6. Optional live Accessibility snapshot on device
        if (accessibilityProbe != null) {
            metrics += measure("Live Accessibility snapshot", warmup = 2, iterations = 12) {
                accessibilityProbe()
            }
        }

        return metrics
    }

    fun formatReport(metrics: List<Metric>): String {
        return metrics.joinToString("\n") { m ->
            "• ${m.name}: p50 = %.2f ms · p95 = %.2f ms".format(m.p50Ms, m.p95Ms)
        }
    }
}
