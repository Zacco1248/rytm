package com.zacco.rytm.domain.run

import com.zacco.rytm.domain.ingest.Ingest
import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.ActivityType
import com.zacco.rytm.domain.model.Source
import com.zacco.rytm.domain.time.RytmTime
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Przypadek z 31.12: Rytm zaczął marszem, po 3,5 min Samsung Health przejął czujniki i nagrał cały bieg. */
class RunMergeTest {
    private val zones = RunZones.of(190, 58)
    private val day = LocalDate.of(2026, 12, 31)
    private val rytmStart = LocalDateTime.of(2026, 12, 31, 14, 49, 30).atZone(RytmTime.zone).toInstant()
    private val samsungStart = LocalDateTime.of(2026, 12, 31, 14, 53, 0).atZone(RytmTime.zone).toInstant()

    /** Zapis z zegarka: 19 min, 12 min biegu w planie, ale tętno tylko z początku i 0,30 km. */
    private fun rytmLog(rpe: Int? = 9) = RunLog(
        id = "run-1", startedAtMs = rytmStart.toEpochMilli(), endedAtMs = rytmStart.toEpochMilli() + 19 * 60_000L,
        step = 1, mode = RunMode.CONTINUOUS, place = RunPlace.OUTDOOR, withPartner = true,
        plannedRunSec = 720, runSec = 720, movingSec = 19 * 60, distanceM = 300.0, runDistanceM = 20.0,
        avgHr = 99, runAvgHr = 99, hrHighSec = 0, zones = zones, rpe = rpe, hrCoverage = 0.1,
    )

    private val rytmActivity = Activity(
        id = "run-1", type = ActivityType.CARDIO, start = rytmStart, durationMin = 19, rpe = 9, avgHr = 99, kcal = null,
        source = Source.WATCH_APP, notes = "Bieg z Rytmem · krok 1", distanceM = 300.0,
    )

    private val samsungSeries = List(30) { i -> if (i < 3) 120 + i * 10 else 160 + (i % 4) }

    private val samsungActivity = Activity(
        id = "hc-1", type = ActivityType.CARDIO, start = samsungStart, durationMin = 15, rpe = null, avgHr = 160, kcal = 186,
        source = Source.HEALTH_CONNECT, notes = "Bieg", distanceM = 2280.0, hrSeries = samsungSeries,
    )

    @Test
    fun brokenWatchDataIsFlaggedAndHeartRateNotScored() {
        val log = rytmLog()
        assertNotNull(log.dataIssue)
        assertNull(RunScoring.score(log).hrControl, "tętno z 10% biegu nie może dać „tętno w normie 100%”")
        assertTrue(RunScoring.insights(log, null).first().startsWith("Zegarek zgubił"))
    }

    @Test
    fun dedupTakesSamsungMeasurementsButKeepsRytmRun() {
        val kept = Ingest.dedupActivities(listOf(rytmActivity to "com.zacco.rytm", samsungActivity to RunMerge.SAMSUNG))
        assertEquals(1, kept.size)
        val a = kept.single()
        assertEquals("run-1", a.id)
        assertEquals(9, a.rpe)
        assertEquals(2280.0, a.distanceM)
        assertEquals(160, a.avgHr)
        assertEquals(186, a.kcal)
        assertEquals(RunMerge.SAMSUNG, a.measuredBy)
        assertEquals(samsungSeries, a.hrSeries)
    }

    @Test
    fun mergedRunGetsRealPaceAndHeartRate() {
        val a = Ingest.dedupActivities(listOf(rytmActivity to "com.zacco.rytm", samsungActivity to RunMerge.SAMSUNG)).single()
        val merged = RunMerge.apply(rytmLog(), a, zones)
        assertEquals("Samsung Health", merged.measuredBy)
        assertNull(merged.dataIssue)
        val pace = assertNotNull(merged.runPaceSecPerKm)
        assertTrue(pace in 390..420, "tempo $pace s/km, Samsung pokazał 6:44")
        val high = assertNotNull(RunScoring.highShare(merged))
        assertTrue(high > 0.8, "tętno ponad granicą $high")
        val score = RunScoring.score(merged)
        assertTrue((score.hrControl ?: 100) < 20)
        assertTrue(score.execution < 80, "${score.execution}")
        assertTrue(RunScoring.insights(merged, null).any { it.contains("Samsung Health") })
    }

    @Test
    fun tooHardFirstRunStaysOnStepOneWithWalkBreaks() {
        val a = Ingest.dedupActivities(listOf(rytmActivity to "com.zacco.rytm", samsungActivity to RunMerge.SAMSUNG)).single()
        val merged = RunMerge.apply(rytmLog(), a, zones)
        val p = RunProgression.progress(listOf(merged), emptyList(), emptyMap(), RunDayContext(day.plusDays(2)), zones)
        assertEquals(RunVerdict.STEP_BACK, p.lastVerdict)
        assertEquals(1, p.step)
        assertEquals(RunMode.INTERVALS, p.suggestedMode)
        assertTrue(p.reasons.first().contains("zostajemy przy kroku 1"), p.reasons.toString())
        assertTrue(p.reasons.any { it.contains("ponad granicą") }, p.reasons.toString())
    }

    @Test
    fun tooFastWithoutHighRpeRepeatsStep() {
        val a = Ingest.dedupActivities(listOf(rytmActivity.copy(rpe = 5) to "com.zacco.rytm", samsungActivity to RunMerge.SAMSUNG)).single()
        val merged = RunMerge.apply(rytmLog(rpe = 5), a, zones)
        assertEquals(RunVerdict.REPEAT, RunProgression.verdict(merged))
    }

    @Test
    fun seriesBucketsEveryThirtySecondsAndFillsGaps() {
        val start = Instant.parse("2026-12-31T13:53:00Z")
        val samples = listOf(
            start.plusSeconds(5) to 100, start.plusSeconds(20) to 110,
            // 30–60 s bez próbek: bierze poprzednią wartość
            start.plusSeconds(65) to 150,
            start.plusSeconds(200) to 999, // poza zakresem tętna
        )
        assertEquals(listOf(105, 105, 150), RunMerge.series(samples, start, start.plusSeconds(90)))
    }

    @Test
    fun ownBetterRunIsNotOverwritten() {
        val good = rytmActivity.copy(distanceM = 2200.0)
        assertTrue(!Ingest.betterMeasured(samsungActivity, good))
    }
}
