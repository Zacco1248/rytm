package com.zacco.rytm.domain.run

import com.zacco.rytm.domain.model.BodyArea
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunCoachTest {
    private val zones = RunZones.of(maxHr = 190, restingHr = 60) // easyTop 158, walkAt 167, resume 148
    private val t0 = 1_000_000L

    /** Symulacja: co sekundę tętno z [hr] i dystans przy prędkości [mps] (m/s). */
    private class Sim(var state: RunState, var now: Long) {
        var dist = 0.0
        val cues = mutableListOf<Cue>()
        fun run(sec: Int, hr: (RunState) -> Int?, mps: Double = 2.5, moving: Boolean = true) {
            repeat(sec) {
                now += 1000
                if (moving) dist += if (state.phase == SegmentKind.RUN) mps else mps / 2
                val pace = if (mps > 0) 1000 / mps else null
                val (s, c) = RunCoach.tick(state, now, hr(state), dist, pace, moving)
                state = s
                cues += c
            }
        }
    }

    private fun sim(step: Int, mode: RunMode, settings: RunSettings = RunSettings(mode = mode), easy: Int? = null): Sim {
        val (s, c) = RunCoach.start("r1", RunProgram.session(step, mode), settings, zones, easy, t0)
        return Sim(s, t0).also { it.cues += c }
    }

    @Test
    fun zonesFromReserve() {
        assertEquals(158, zones.easyTop)
        assertEquals(167, zones.walkAt)
        assertEquals(148, zones.resumeAt)
        assertEquals(2, zones.zone(140))
        assertEquals(5, zones.zone(185))
    }

    @Test
    fun intervalsGoThroughAllSegmentsAndFinish() {
        val sim = sim(1, RunMode.INTERVALS)
        assertEquals(CueType.SEGMENT, sim.cues.first().type)
        val plan = sim.state.plan
        sim.run(plan.totalSec + 5, { 140 })
        assertTrue(sim.state.finished)
        assertEquals(CueType.FINISH, sim.cues.last().type)
        // Rozgrzewka + 6 biegów + 5 marszów + schłodzenie = 13 odcinków, każda zmiana z komunikatem.
        assertEquals(13, sim.cues.count { it.type == CueType.SEGMENT })
        assertEquals(12, sim.cues.count { it.type == CueType.PRE_CHANGE })
        val log = RunLog.of(sim.state, rpe = 5, pain = emptySet(), kcal = 200)
        assertEquals(360, log.runSec)
        assertEquals(1.0, log.completion, 0.01)
        assertEquals(RunVerdict.ADVANCE, RunProgression.verdict(log))
    }

    @Test
    fun highHeartRateFirstSlowDownThenWalkThenBackToRun() {
        val sim = sim(4, RunMode.CONTINUOUS)
        sim.run(RunProgram.WARMUP_SEC, { 110 })
        assertEquals(SegmentKind.RUN, sim.state.phase)
        // 16 s ponad 158: „zwolnij”; dalej ponad 167 przez 25 s: marsz.
        sim.run(20, { 160 })
        assertTrue(sim.cues.any { it.type == CueType.SLOW_DOWN })
        sim.run(26, { 170 })
        assertTrue(sim.state.walkBreak)
        assertEquals(SegmentKind.WALK, sim.state.phase)
        assertEquals(CueType.WALK_NOW, sim.cues.last { it.type != CueType.SPLIT }.type)
        // Tętno spada poniżej 148: po co najmniej 45 s marszu i 10 s spokoju wracamy do biegu.
        sim.run(30, { 150 })
        assertTrue(sim.state.walkBreak)
        sim.run(30, { 140 })
        assertFalse(sim.state.walkBreak)
        assertTrue(sim.cues.any { it.type == CueType.RUN_AGAIN })
        assertEquals(1, sim.state.walkBreaks)
    }

    @Test
    fun walkBreakEndsAfterMaxEvenWithHighHr() {
        val sim = sim(4, RunMode.CONTINUOUS)
        sim.run(RunProgram.WARMUP_SEC, { 110 })
        sim.run(30, { 175 })
        assertTrue(sim.state.walkBreak)
        sim.run(RunCoach.WALK_MAX_SEC + 2, { 165 })
        assertFalse(sim.state.walkBreak)
    }

    @Test
    fun segmentTimeCountsWalkBreaksAndLogHasWalkShare() {
        val sim = sim(1, RunMode.CONTINUOUS)
        sim.run(RunProgram.WARMUP_SEC, { 110 })
        sim.run(60, { 140 })
        sim.state = RunCoach.walkNow(sim.state, sim.now)
        sim.run(60, { 140 })
        assertFalse(sim.state.walkBreak) // ręczny marsz: najmniej 60 s, potem tętno spokojne, więc wracamy
        sim.run(12 * 60, { 140 })
        assertEquals(SegmentKind.COOLDOWN, sim.state.phase)
        val log = RunLog.of(sim.state, 6, emptySet(), null)
        assertEquals(720, log.plannedRunSec)
        assertTrue(log.walkBreakSec in 59..61, "walk ${log.walkBreakSec}")
        assertEquals(1.0, log.completion, 0.01)
        assertTrue(log.walkShare < 0.1)
    }

    @Test
    fun autoPauseStopsSegmentClockButNotTotal() {
        val sim = sim(1, RunMode.INTERVALS)
        sim.run(60, { 100 })
        val before = sim.state.segElapsedMs
        sim.run(30, { 100 }, moving = false)
        assertEquals(before, sim.state.segElapsedMs)
        assertTrue(sim.state.autoPaused)
        sim.state = RunCoach.end(sim.state, sim.now)
        val log = RunLog.of(sim.state, null, emptySet(), null)
        assertEquals(60, log.movingSec)
        assertEquals(90, ((log.endedAtMs - log.startedAtMs) / 1000).toInt())
    }

    @Test
    fun autoPauseOffKeepsClockRunning() {
        val sim = sim(1, RunMode.INTERVALS, RunSettings(mode = RunMode.INTERVALS, autoPause = false))
        sim.run(30, { 100 }, moving = false)
        assertEquals(30_000, sim.state.segElapsedMs)
    }

    @Test
    fun partnerModeSpeaksOnlyKeyCuesAndHasLongerCooldown() {
        val solo = sim(6, RunMode.CONTINUOUS)
        val partner = sim(6, RunMode.CONTINUOUS, RunSettings(withPartner = true))
        for (s in listOf(solo, partner)) {
            s.run(RunProgram.WARMUP_SEC, { 110 })
            s.run(5 * 60, { 162 })
        }
        val soloSlow = solo.cues.filter { it.type == CueType.SLOW_DOWN }
        val partnerSlow = partner.cues.filter { it.type == CueType.SLOW_DOWN }
        assertTrue(soloSlow.size > partnerSlow.size, "solo ${soloSlow.size}, z kimś ${partnerSlow.size}")
        assertTrue(soloSlow.all { it.speak })
        assertTrue(partnerSlow.none { it.speak })
        // Zmiana odcinka zawsze głosem.
        assertTrue(partner.cues.filter { it.type == CueType.SEGMENT }.all { it.speak })
        // Granica tętna ta sama.
        assertEquals(solo.state.zones, partner.state.zones)
    }

    @Test
    fun tooFastEarlyInRunWhenEasyPaceKnown() {
        val sim = sim(4, RunMode.CONTINUOUS, easy = 420) // 7:00 /km
        sim.run(RunProgram.WARMUP_SEC, { 110 })
        sim.run(120, { 135 }, mps = 3.0) // 5:33 /km, tętno jeszcze niskie
        assertTrue(sim.cues.any { it.type == CueType.TOO_FAST })
    }

    @Test
    fun noPaceCuesOnTreadmillOrWithoutHistory() {
        val tm = sim(4, RunMode.CONTINUOUS, RunSettings(place = RunPlace.TREADMILL), easy = 420)
        val first = sim(4, RunMode.CONTINUOUS, easy = null)
        for (s in listOf(tm, first)) {
            s.run(RunProgram.WARMUP_SEC, { 110 })
            s.run(240, { 135 }, mps = 3.0)
            assertTrue(s.cues.none { it.type == CueType.TOO_FAST })
        }
        assertTrue(tm.cues.none { it.type == CueType.SPLIT })
        assertTrue(first.cues.any { it.type == CueType.SPLIT })
    }

    @Test
    fun goalStepRunsUntilFiveKilometres() {
        val sim = sim(11, RunMode.CONTINUOUS)
        sim.run(RunProgram.WARMUP_SEC, { 110 })
        assertTrue(sim.state.isDistanceSegment())
        assertNull(sim.state.segmentLeftSec())
        sim.run(30 * 60, { 150 }, mps = 2.5) // 4,5 km
        assertEquals(SegmentKind.RUN, sim.state.phase)
        assertNotNull(sim.state.distanceLeftM())
        sim.run(4 * 60, { 150 }, mps = 2.5)
        assertEquals(SegmentKind.COOLDOWN, sim.state.phase)
        assertTrue(sim.cues.any { it.type == CueType.LAST_MINUTE })
        val log = RunLog.of(RunCoach.end(sim.state, sim.now), 6, emptySet(), null)
        assertTrue(RunProgression.reachedGoal(log))
    }

    @Test
    fun skipWarmupAndEndEarly() {
        val sim = sim(2, RunMode.INTERVALS)
        val (s, c) = RunCoach.skip(sim.state, sim.now)
        assertEquals(SegmentKind.RUN, s.phase)
        assertEquals(CueType.SEGMENT, c.single().type)
        val ended = RunCoach.end(s, sim.now + 1000)
        assertTrue(ended.finished)
        val log = RunLog.of(ended, 9, setOf(BodyArea.KNEES), null)
        assertEquals(RunVerdict.STEP_BACK, RunProgression.verdict(log))
    }

    @Test
    fun distanceContinuesAfterHealthServicesCounterRestarts() {
        val sim = sim(1, RunMode.INTERVALS)
        sim.run(100, { 120 }, mps = 2.0)
        val before = sim.state.distanceM
        assertTrue(before > 50)
        sim.dist = 0.0 // nowy trening w Health Services po restarcie procesu
        sim.run(10, { 120 }, mps = 2.0)
        assertTrue(sim.state.distanceM > before, "${sim.state.distanceM} > $before")
    }

    @Test
    fun stateSurvivesJsonRoundTrip() {
        val sim = sim(3, RunMode.CONTINUOUS)
        sim.run(400, { 150 })
        val json = kotlinx.serialization.json.Json { encodeDefaults = true; allowStructuredMapKeys = true }
        val text = json.encodeToString(RunState.serializer(), sim.state)
        assertEquals(sim.state, json.decodeFromString(RunState.serializer(), text))
    }
}
