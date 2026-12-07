package com.zacco.rytm.domain.planner

import com.zacco.rytm.domain.coach.CoachData
import com.zacco.rytm.domain.coach.CoachEngine
import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.ActivityType
import com.zacco.rytm.domain.model.DayKind
import com.zacco.rytm.domain.model.Intensity
import com.zacco.rytm.domain.model.StrengthFocus
import com.zacco.rytm.domain.model.Source
import com.zacco.rytm.domain.profile.NutritionTargets
import com.zacco.rytm.domain.time.RytmTime
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Regeneracja po sesji dużo cięższej niż zwykle (np. 20 km biegu) i kcal po długim wysiłku. */
class HardSessionsTest {
    private val monday = LocalDate.of(2026, 12, 7)
    private val saturday = monday.plusDays(5)

    private fun run(date: LocalDate, minutes: Int, rpe: Int, kcal: Int? = null, id: String = "$date") = Activity(
        id, ActivityType.CARDIO, date.atTime(LocalTime.of(9, 0)).atZone(RytmTime.zone).toInstant(),
        minutes, rpe, null, kcal, Source.MANUAL,
    )

    @Test
    fun `days scale with load and duration`() {
        assertEquals(0, HardSessions.daysFor(load = 270, minutes = 45, typical = 300))
        assertEquals(2, HardSessions.daysFor(load = 600, minutes = 75, typical = 300))
        assertEquals(3, HardSessions.daysFor(load = 840, minutes = 120, typical = 300)) // 20 km w ok. 2 h
        assertEquals(4, HardSessions.daysFor(load = 1200, minutes = 150, typical = 300))
        // Dla kogoś, kto zwykle biega długo, 2 h to nie wyjątek.
        assertEquals(0, HardSessions.daysFor(load = 600, minutes = 80, typical = 500))
    }

    @Test
    fun `typical session comes from recent history`() {
        val history = (1..6).map { run(monday.minusDays(it * 3L), 45, 5, id = "h$it") } // 225 → podłoga 300
        val long = run(monday, 120, 7)
        val found = HardSessions.find(history + long, monday)
        assertEquals(1, found.size)
        assertEquals(3, found.single().days)
        assertEquals(300, found.single().typicalLoad)
    }

    @Test
    fun `after 20 km week gets lighter for three days`() {
        val engine = CoachEngine()
        // Sobota: 20 km, 2 h, RPE 7. Patrzymy z niedzieli na kolejne dni.
        val data = CoachData(today = saturday.plusDays(1), activities = listOf(run(saturday, 120, 7, kcal = 1600)))
        val week = engine.week(data).days.associateBy { it.date }
        val sunday = week.getValue(saturday.plusDays(1)).plan
        assertTrue(sunday.kind == DayKind.MOBILITY || sunday.kind == DayKind.REST, "dzień po: spacer i mobilność albo odpoczynek")

        val nextWeek = engine.week(data.copy(today = saturday.plusDays(2))).days.associateBy { it.date }
        val mon = nextWeek.getValue(saturday.plusDays(2)).plan
        if (mon.kind == DayKind.STRENGTH) assertEquals(StrengthFocus.UPPER, mon.focus, "dzień 2: bez nóg")
        assertTrue(mon.intensity <= Intensity.MODERATE)
        assertTrue(mon.rationale.any { it.contains("po długim wysiłku") } || mon.kind == DayKind.REST)
    }

    @Test
    fun `rest days replace training right after`() {
        val ctx = PlanningContext(
            today = monday,
            hardSessions = listOf(HardSession(monday.minusDays(1), 150, 1200, 300, days = 4)),
        )
        val week = WeekPlanner().planWeek(monday, ctx)
        val mon = week.first { it.date == monday }
        assertEquals(DayKind.MOBILITY, mon.kind)
        // Wtorek to stały sport: zostaje, ale z ostrzeżeniem.
        val tue = week.first { it.date.dayOfWeek == DayOfWeek.TUESDAY }
        assertEquals(DayKind.FIXED_SPORT, tue.kind)
        assertTrue(tue.warnings.any { it.contains("spokojniej") })
    }

    @Test
    fun `long session moves a quarter of kcal to the next day and adds mostly carbs`() {
        val engine = CoachEngine()
        val data = CoachData(today = saturday, activities = listOf(run(saturday, 120, 7, kcal = 1600)))
        assertEquals(900, engine.trainingKcal(data, saturday)) // 1600 × 0,75 × 0,75
        assertEquals(300, engine.trainingKcal(data, saturday.plusDays(1))) // 1600 × 0,75 × 0,25
        val t = NutritionTargets().withTraining(900)
        assertEquals(185, t.proteinG)
        assertTrue(t.carbsG > 400)
    }
}
