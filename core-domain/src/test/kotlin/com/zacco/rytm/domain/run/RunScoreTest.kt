package com.zacco.rytm.domain.run

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunScoreTest {
    private val zones = RunZones.of(190, 60)

    private fun log(runSec: Int = 1200, dist: Double? = 3000.0, hr: Int? = 150, high: Int = 0, walk: Int = 0, place: RunPlace = RunPlace.OUTDOOR) = RunLog(
        id = "r", startedAtMs = 0, endedAtMs = 1_800_000, step = 4, mode = RunMode.CONTINUOUS, place = place,
        plannedRunSec = 1200, runSec = runSec - walk, walkBreakSec = walk, movingSec = 1800, runDistanceM = dist,
        runAvgHr = hr, hrHighSec = high, zones = zones,
    )

    @Test
    fun perfectRunScoresHigh() {
        val s = RunScoring.score(log())
        assertEquals(100, s.execution)
        assertEquals(100, s.hrControl)
        assertEquals(1.0, s.metersPerBeat) // 150 m/min ÷ 150
        assertEquals(2000, s.fiveKmSec) // 6:40 /km
    }

    @Test
    fun highHeartRateAndWalkingLowerTheScore() {
        val s = RunScoring.score(log(high = 600, walk = 300))
        assertTrue(s.execution in 50..80, "${s.execution}")
        assertTrue(s.hrControl!! < 60)
    }

    @Test
    fun vo2EstimateIsPlausible() {
        // 150 m/min przy 69% rezerwy tętna: ok. 40 ml/kg/min.
        val v = RunScoring.vo2FromRun(log())
        assertNotNull(v)
        assertTrue(v in 35.0..48.0, "$v")
        assertNull(RunScoring.vo2FromRun(log(place = RunPlace.TREADMILL)))
        assertNull(RunScoring.vo2FromRun(log(hr = 100)))
        assertNull(RunScoring.vo2FromRun(log(runSec = 300)))
    }

    @Test
    fun samsungVo2WinsOverEstimate() {
        assertEquals(Vo2Max(44.0, MetricSource.SAMSUNG), RunScoring.vo2Max(44.0, listOf(log()), 190, 60))
        assertEquals(MetricSource.ESTIMATE, RunScoring.vo2Max(null, listOf(log()), 190, 60)!!.source)
        assertEquals(Vo2Max(48.5, MetricSource.ESTIMATE), RunScoring.vo2Max(null, emptyList(), 190, 60))
        assertNull(RunScoring.vo2Max(null, emptyList(), 190, null))
    }

    @Test
    fun insightsCompareWithPrevious() {
        val prev = log(dist = 2700.0)
        val now = log(dist = 3000.0)
        val tips = RunScoring.insights(now, prev)
        assertTrue(tips.any { it.contains("Wydolność w górę") })
        assertTrue(tips.any { it.startsWith("Tempo biegu 6:40") })
    }
}
