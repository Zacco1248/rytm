package com.zacco.rytm.domain.coach

import com.zacco.rytm.domain.exercise.ExerciseGuide
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.model.DailyCheckIn
import com.zacco.rytm.domain.model.DayKind
import com.zacco.rytm.domain.model.Intensity
import com.zacco.rytm.domain.model.PlannedDay
import com.zacco.rytm.domain.model.StrengthFocus
import com.zacco.rytm.domain.planner.Equipment
import com.zacco.rytm.domain.planner.EquipmentKind
import com.zacco.rytm.domain.planner.ExerciseLibrary
import com.zacco.rytm.domain.profile.UserProfile
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackCareTest {
    // Wtorek 2026-12-22 to siatkówka w domyślnym tygodniu, środa squash, czwartek siatkówka, poniedziałek siła.
    private val monday = LocalDate.of(2026, 12, 21)

    private fun names(day: PlannedDay?) = day?.workout?.exercises.orEmpty().map { ExerciseGuide.key(it.name) }

    @Test
    fun everyRoutineExerciseHasDescriptionAndNoBackArch() {
        val all = BackCare.RELIEF + BackCare.STRENGTHEN
        assertEquals(emptyList(), all.filter { ExerciseGuide.find(it.name) == null }.map { it.name })
        assertTrue(all.none { ExerciseGuide.key(it.name) in setOf("superman", "kot–krowa", "brzuszki") })
    }

    @Test
    fun strengthSessionSwapsCrunchesAndAddsCore() {
        val lib = ExerciseLibrary(Equipment(kind = EquipmentKind.DUMBBELLS))
        val w = lib.workoutFor(PlannedDay(monday, DayKind.STRENGTH, "Siła", Intensity.MODERATE, StrengthFocus.FULL_BODY))!!
        // Zależnie od bloku: brzuszki albo odwrotne brzuszki.
        val crunch = setOf("brzuszki", "odwrotne brzuszki")
        assertTrue(w.exercises.any { ExerciseGuide.key(it.name) in crunch })
        val out = BackCare.adjust(w.exercises).map { ExerciseGuide.key(it.name) }
        assertTrue(out.none { it in crunch })
        assertTrue("mcgill curl-up" in out)
        // Dwa ćwiczenia wzmacniające dołożone na koniec, bez dubli.
        assertEquals(w.exercises.size + 2, out.size)
        assertEquals(2, BackCare.STRENGTHEN.count { ExerciseGuide.key(it.name) in out })
        assertEquals(out.size, out.toSet().size)
        // Druga zmiana nie dokłada kolejnych.
        assertEquals(out.size, BackCare.adjust(BackCare.adjust(w.exercises)).size)
    }

    @Test
    fun mobilityStartsWithStrengtheningAndDropsCow() {
        val w = ExerciseLibrary(backCare = true).workoutFor(PlannedDay(monday, DayKind.MOBILITY, "Mobilność 30 min", Intensity.LOW))!!
        val keys = w.exercises.map { ExerciseGuide.key(it.name) }
        assertEquals(BackCare.STRENGTHEN.map { ExerciseGuide.key(it.name) }, keys.take(BackCare.STRENGTHEN.size))
        assertTrue("kot–krowa" !in keys && "koci grzbiet" in keys)
    }

    @Test
    fun engineSuggestsReliefAroundMatchesAndStrengthOtherwise() {
        val profile = UserProfile(backCare = true)
        val engine = CoachEngine()
        val matchDay = engine.today(CoachData(today = monday.plusDays(1), profile = profile))
        assertEquals(BackCare.RELIEF_TITLE, matchDay.backCare?.name)
        assertTrue(matchDay.plan.rationale.any { "Przed grą" in it })
        // Piątek po czwartkowej siatkówce: rozluźnienie.
        val afterMatch = engine.today(CoachData(today = monday.plusDays(4), profile = profile))
        assertEquals(BackCare.RELIEF_TITLE, afterMatch.backCare?.name)
        // Sesja siłowa poza okolicą meczu dostaje wzmocnienie, więc bez osobnej karty.
        val strengthDay = (0..6L).map { engine.today(CoachData(today = monday.plusDays(it), profile = profile)) }
            .first { it.plan.kind == DayKind.STRENGTH && it.plan.date.minusDays(1).dayOfWeek !in profile.planner.fixedSports }
        assertTrue(BackCare.STRENGTHEN.count { ExerciseGuide.key(it.name) in names(strengthDay.plan) } >= 2)
        assertNull(strengthDay.backCare)
    }

    @Test
    fun soreLowerBackShowsReliefEvenWithoutOption() {
        val data = CoachData(
            today = monday,
            checkIns = listOf(DailyCheckIn(monday, 3, 3, setOf(BodyArea.LOWER_BACK))),
        )
        val s = CoachEngine().today(data)
        assertNotNull(s.backCare)
        assertTrue(s.plan.rationale.any { "Lędźwie bolą" in it })
        assertTrue(names(s.plan).none { it.startsWith("martwy ciąg") })
    }

    @Test
    fun withoutOptionNothingChanges() {
        val s = CoachEngine().today(CoachData(today = monday.plusDays(1)))
        assertNull(s.backCare)
        assertTrue(s.plan.rationale.none { "Lędźwie" in it || "Przed grą" in it })
    }
}
