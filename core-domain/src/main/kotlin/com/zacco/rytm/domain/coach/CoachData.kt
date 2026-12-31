package com.zacco.rytm.domain.coach

import com.zacco.rytm.domain.habits.DefaultHabits
import com.zacco.rytm.domain.habits.Habit
import com.zacco.rytm.domain.habits.HabitLog
import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.BodyMetrics
import com.zacco.rytm.domain.model.DailyCheckIn
import com.zacco.rytm.domain.model.DailyMetrics
import com.zacco.rytm.domain.model.DayNote
import com.zacco.rytm.domain.model.NutritionDay
import com.zacco.rytm.domain.profile.UserProfile
import com.zacco.rytm.domain.workout.SetLog
import java.time.Instant
import java.time.LocalDate

/**
 * Wszystkie dane, z których składamy ekrany „Dziś”, „Tydzień” i „Sylwetka”.
 * Warstwa danych zbiera je z bazy, a [CoachEngine] liczy z nich wszystko bez Androida.
 */
data class CoachData(
    val today: LocalDate,
    /** Co najmniej 35 dni wstecz: 28 dni na obciążenie przewlekłe plus bieżący tydzień. */
    val activities: List<Activity> = emptyList(),
    /** Dzień = noc zakończona tego dnia (sen, tętno spoczynkowe) plus kroki i kcal z tego dnia. */
    val metrics: List<DailyMetrics> = emptyList(),
    val checkIns: List<DailyCheckIn> = emptyList(),
    val nutrition: List<NutritionDay> = emptyList(),
    /** Pojedyncze ważenia (jeden wpis na pomiar), co najmniej 5 tygodni wstecz. */
    val weighIns: List<BodyMetrics> = emptyList(),
    val habitLogs: List<HabitLog> = emptyList(),
    /** Dni, w które stały sport albo trening personalny został odwołany. */
    val cancelled: Set<LocalDate> = emptySet(),
    /** „Dziś wolne” i alkohol. */
    val dayNotes: List<DayNote> = emptyList(),
    /** Dziennik serii (ok. 4 miesiące), do progresji ciężaru. */
    val sets: List<SetLog> = emptyList(),
    val habits: List<Habit> = DefaultHabits.all,
    val profile: UserProfile = UserProfile(),
    /** Dni zmienione w rozmowie z trenerem AI. */
    val overrides: List<DayOverride> = emptyList(),
    /** Plany siłowe tygodni od trenera AI (obowiązują, gdy zatwierdzone). */
    val weekPlans: List<WeekPlan> = emptyList(),
    /** Kiedy ostatnio udała się synchronizacja z Health Connect. */
    val lastSync: Instant? = null,
    /** Biegi programu (z zegarka) z ostatnich miesięcy. */
    val runs: List<com.zacco.rytm.domain.run.RunLog> = emptyList(),
    /** Dystans biegów z Samsung Health (id aktywności → m), do oceny kroku i 5 km. */
    val runDistances: Map<String, Double> = emptyMap(),
    /** Ostatni VO2max z Samsung Health (Health Connect), jeśli zegarek go zapisuje. */
    val vo2max: Double? = null,
)
