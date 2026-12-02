package cn.shixin.diary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiaryPolarityAcceptanceTest {
    @Test
    fun developerSamplesKeepThePublishedExamplesAndProtectKnownCounterexamples() {
        val results = evaluate("emotion-dev.tsv")
        assertTrue(results.size >= 40)
        assertEquals(0, results.count { it.isWrong })
    }

    @Test
    fun independentCoarsePredictionsReachThePrecisionGate() {
        val results = evaluate("emotion-holdout.tsv")
        val decided = results.filter { it.observed != null }
        val correct = decided.count { !it.isWrong }
        assertEquals(20, results.size)
        assertTrue("At least one positive and one negative result must be covered",
            decided.any { it.observed == DiaryPolarity.POSITIVE } && decided.any { it.observed == DiaryPolarity.NEGATIVE })
        assertTrue("Independent precision below 90%: $correct/${decided.size}",
            correct * 100 >= decided.size * 90)
        assertEquals("No coarse label may be put on an independent counterexample", 0,
            results.count { it.expected == null && it.observed != null })
    }

    private data class Sample(
        val kind: String,
        val expected: DiaryPolarity?,
        val observed: DiaryPolarity?
    ) {
        val isWrong: Boolean get() = observed != null && observed != expected
    }

    private fun evaluate(fixture: String): List<Sample> {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream(fixture)) { "Missing $fixture" }
        val results = stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
                val (kind, direction, _, text) = line.split('\t', limit = 4)
                val result = (null as EmotionOverview?).effectiveEmotion(text)
                val observed = result.polarity.takeIf { result.polaritySource == DiaryEmotionSource.POLARITY_RULE }
                val expected = DiaryPolarity.entries.firstOrNull { it.name.equals(direction, ignoreCase = true) }
                Sample(kind, expected, observed)
            }.toList()
        }
        fun report(group: String, rows: List<Sample>) {
            val decided = rows.count { it.observed != null }
            val wrong = rows.count { it.isWrong }
            println("$fixture $group total=${rows.size} labeled=${rows.count { it.expected != null }} " +
                "correct=${decided - wrong} wrong=$wrong abstained=${rows.size - decided}")
        }
        report("all", results)
        results.groupBy(Sample::kind).forEach { (kind, rows) -> report(kind, rows) }
        return results
    }
}
