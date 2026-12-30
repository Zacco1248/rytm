package com.zacco.rytm.domain.run

import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.ActivityType
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.model.Source
import com.zacco.rytm.domain.readiness.ReadinessLevel
import com.zacco.rytm.domain.time.RytmTime
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunProgressionTest {
    private val day1 = LocalDate.of(2026, 12, 31)
    private val zones = RunZones.of(190, 60)

    private fun ms(d: LocalDate) = d.atTime(LocalTime.of(10, 0)).atZone(RytmTime.zone).toInstant().toEpochMilli()

    private fun log(
        d: LocalDate,
        step: Int,
        rpe: Int? = 5,
        completion: Double = 1.0,
        walk: Int = 0,
        pain: List<BodyArea> = emptyList(),
        mode: RunMode = RunMode.CONTINUOUS,
        distance: Double? = null,
    ): RunLog {
        val plan = RunProgram.session(step, mode)
        val run = (plan.runSec * completion).toInt() - walk
        return RunLog(
            id = "r-$d", startedAtMs = ms(d), endedAtMs = ms(d) + plan.totalSec * 1000L, step = step, mode = mode,
            place = RunPlace.OUTDOOR, plannedRunSec = plan.runSec, runSec = run, walkBreakSec = walk,
            walkBreaks = if (walk > 0) 1 else 0, movingSec = plan.totalSec, rpe = rpe, pain = pain.map { it.name },
            runDistanceM = distance, bodyDistanceM = distance, targetDistanceM = plan.targetDistanceM, runAvgHr = 150, zones = zones,
        )
    }

    private fun progress(logs: List<RunLog>, today: LocalDate, ctx: RunDayContext = RunDayContext(today), ext: List<Activity> = emptyList()) =
        RunProgression.progress(logs, ext, emptyMap(), ctx, zones)

    @Test
    fun firstRunStartsAtStepOneContinuous() {
        val p = progress(emptyList(), day1)
        assertEquals(1, p.step)
        assertEquals(RunMode.CONTINUOUS, p.suggestedMode)
        assertEquals("Bieg 12 min ciągiem", p.continuous.title)
        assertEquals("6 × 1 min biegu / 2 min marszu", p.intervals.title)
        assertNull(p.lastRun)
    }

    @Test
    fun progressCountsRunsNotWeeks() {
        val logs = listOf(log(day1, 1), log(day1.plusDays(2), 2), log(day1.plusDays(6), 3))
        val p = progress(logs, day1.plusDays(8))
        assertEquals(4, p.step)
        assertEquals(3, p.runsDone)
        assertEquals(RunVerdict.ADVANCE, p.lastVerdict)
    }

    @Test
    fun hardRunRepeatsAndPainStepsBack() {
        assertEquals(2, progress(listOf(log(day1, 2, rpe = 7)), day1.plusDays(2)).step)
        assertEquals(1, progress(listOf(log(day1, 2, rpe = 9)), day1.plusDays(2)).step)
        val pain = progress(listOf(log(day1, 3, pain = listOf(BodyArea.LOWER_BACK))), day1.plusDays(2))
        assertEquals(2, pain.step)
        assertEquals(RunMode.INTERVALS, pain.suggestedMode)
    }

    @Test
    fun muchWalkingInContinuousRepeatsAndSuggestsIntervals() {
        val p = progress(listOf(log(day1, 4, walk = 400)), day1.plusDays(2))
        assertEquals(4, p.step)
        assertEquals(RunMode.INTERVALS, p.suggestedMode)
    }

    @Test
    fun gapsStepBack() {
        assertEquals(5, RunProgression.afterGap(6, 10))
        assertEquals(4, RunProgression.afterGap(6, 20))
        assertEquals(3, RunProgression.afterGap(6, 40))
        val p = progress(listOf(log(day1, 5)), day1.plusDays(10))
        assertEquals(5, p.step)
        assertTrue(p.reasons.any { it.contains("Przerwa") })
    }

    @Test
    fun dayAfterMatchWithBackCareSuggestsIntervals() {
        val ctx = RunDayContext(day1, matchYesterday = true, backCare = true)
        assertEquals(RunMode.INTERVALS, progress(emptyList(), day1, ctx).suggestedMode)
        val sore = RunDayContext(day1, sore = setOf(BodyArea.LOWER_BACK))
        val p = progress(emptyList(), day1, sore)
        assertEquals(RunMode.INTERVALS, p.suggestedMode)
        assertTrue(p.reasons.any { it.contains("lędźwie", ignoreCase = true) })
        assertEquals(RunMode.INTERVALS, progress(emptyList(), day1, RunDayContext(day1, readiness = ReadinessLevel.LOW)).suggestedMode)
    }

    @Test
    fun ranYesterdayIsFlagged() {
        val p = progress(listOf(log(day1, 1)), day1.plusDays(1))
        assertTrue(p.ranYesterday)
        assertFalse(progress(listOf(log(day1, 1)), day1.plusDays(2)).ranYesterday)
    }

    @Test
    fun samsungHealthRunCountsAtCurrentStep() {
        val a = Activity("hc1", ActivityType.CARDIO, java.time.Instant.ofEpochMilli(ms(day1.plusDays(2))), 30, rpe = null, avgHr = 150, kcal = 300, source = Source.HEALTH_CONNECT, notes = "Bieg")
        assertTrue(RunProgression.isExternalRun(a))
        val p = progress(listOf(log(day1, 1)), day1.plusDays(4), ext = listOf(a))
        assertEquals(3, p.step) // 1 z Rytmu, potem krok 2 zaliczony biegiem z Samsung Health
        assertTrue(p.lastRun!!.external)
        val short = a.copy(id = "hc2", durationMin = 15)
        assertEquals(2, progress(listOf(log(day1, 1)), day1.plusDays(4), ext = listOf(short)).step)
    }

    @Test
    fun goalReachedAtFiveKilometres() {
        val p = progress(listOf(log(day1, 11, distance = 5_050.0)), day1.plusDays(2))
        assertTrue(p.goalReached)
        assertEquals(RunProgram.totalSteps, p.step)
    }

    @Test
    fun easyPaceIsMedianOfCalmRuns() {
        val logs = listOf(
            log(day1, 3, distance = 3000.0), // 18 min → 6:00
            log(day1.plusDays(2), 4, distance = 3000.0), // 20 min → 6:40
            log(day1.plusDays(4), 5, distance = 3000.0), // 22 min → 7:20
        )
        assertEquals(400, RunProgression.easyPace(logs, zones))
    }

    @Test
    fun programTitlesAndSegments() {
        val s = RunProgram.session(4, RunMode.INTERVALS)
        assertEquals("5 × 3 min biegu / 1:30 marszu", s.title)
        assertEquals(15 * 60, s.runSec)
        assertEquals(SegmentKind.WARMUP, s.segments.first().kind)
        assertEquals(SegmentKind.COOLDOWN, s.segments.last().kind)
        assertEquals(SegmentKind.RUN, s.segments[s.segments.size - 2].kind)
        assertEquals("Bieg 5 km ciągiem", RunProgram.session(11, RunMode.CONTINUOUS).title)
        // Program rośnie łagodnie: najwyżej ok. 20% biegu więcej na krok.
        RunProgram.steps.zipWithNext().forEach { (a, b) ->
            val x = a.continuousRunMin ?: return@forEach
            val y = b.continuousRunMin ?: return@forEach
            assertTrue(y <= x * 1.26, "krok ${b.number}")
        }
    }
}

class RunInPlanTest {
    private val monday = LocalDate.of(2026, 12, 28)

    @Test
    fun runnerProfileGetsProgramStepsInsteadOfGenericRuns() {
        val p = com.zacco.rytm.domain.profile.PersonalProfile(
            activities = listOf(com.zacco.rytm.domain.profile.ActivityChoice.RUN, com.zacco.rytm.domain.profile.ActivityChoice.STRENGTH_HOME),
            goal = com.zacco.rytm.domain.profile.Goal.ENDURANCE,
            strengthDays = listOf(1, 5, 6), strengthPerWeek = 4,
            fixedSports = listOf(
                com.zacco.rytm.domain.profile.FixedSportEntry(2, "Siatkówka", ActivityType.VOLLEYBALL),
                com.zacco.rytm.domain.profile.FixedSportEntry(4, "Siatkówka", ActivityType.VOLLEYBALL),
            ),
        )
        val data = com.zacco.rytm.domain.coach.CoachData(today = monday, profile = p.toUserProfile(monday))
        val week = com.zacco.rytm.domain.coach.CoachEngine().week(data).days.map { it.plan }
        val runs = week.filter { it.kind == com.zacco.rytm.domain.model.DayKind.CARDIO }
        assertTrue(runs.isNotEmpty())
        assertTrue(runs.all { it.cardio?.run != null && it.cardio!!.type == com.zacco.rytm.domain.planner.CardioType.EASY })
        assertTrue(runs.first().title.startsWith("Bieg · krok 1/11"), runs.first().title)
        val today = com.zacco.rytm.domain.coach.CoachEngine().today(data)
        assertTrue(today.run!!.inPlan)
        assertEquals(1, today.run!!.progress.step)
    }

    @Test
    fun noRunTrainerWithoutRunningInProfile() {
        val data = com.zacco.rytm.domain.coach.CoachData(today = monday)
        assertNull(com.zacco.rytm.domain.coach.CoachEngine().today(data).run)
    }
}
