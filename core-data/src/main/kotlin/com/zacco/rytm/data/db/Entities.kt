package com.zacco.rytm.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.zacco.rytm.domain.model.ActivityType
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.model.BodyComposition
import com.zacco.rytm.domain.model.LoadedArea
import com.zacco.rytm.domain.model.Source
import java.time.Instant
import java.time.LocalDate

/**
 * Trening albo inna aktywność. Dla rekordów z Health Connect [id] = id rekordu HC, więc ponowna synchronizacja
 * nadpisuje dane z zegarka, a pola wpisane ręcznie (RPE, notatka, „co obciążyło”) zostają (ActivityDao.upsertFromHealthConnect).
 * Duplikaty z różnych źródeł zostają w bazie; odfiltrowuje je Ingest.dedupActivities przy odczycie.
 */
@Entity(tableName = "activity", indices = [Index("date")])
data class ActivityEntity(
    @PrimaryKey val id: String,
    val type: ActivityType,
    val start: Instant,
    /** Dzień w strefie Warszawa, do szybkich zapytań po zakresie. */
    val date: LocalDate,
    val durationMin: Int,
    val rpe: Int?,
    val avgHr: Int?,
    val kcal: Int?,
    val source: Source,
    val origin: String?,
    val title: String?,
    val notes: String?,
    val loadedAreas: Set<LoadedArea>,
    /** Wersja 5: dystans (m) z zegarka, do programu biegowego. */
    val distanceM: Double? = null,
    /** Wersja 6: tętno co 30 s w trakcie biegu lub marszu, liczby po przecinku. */
    val hrSeries: String? = null,
)

/** Dzień: noc zakończona tego dnia plus kroki i kalorie z tego dnia. */
@Entity(tableName = "daily_metrics")
data class DailyMetricsEntity(
    @PrimaryKey val date: LocalDate,
    val sleepMin: Int?,
    val sleepStart: Instant?,
    val sleepEnd: Instant?,
    val nightRestingHr: Int?,
    val steps: Int?,
    val totalKcal: Int?,
    val updatedAt: Instant,
    /** Wersja 2: zapasowe tętno spoczynkowe z dnia. */
    val dayRestingHr: Int? = null,
    /** Wersja 4: sen wpisany ręcznie (zegarek nie zarejestrował). Synchronizacja go nie nadpisuje. */
    val sleepManual: Boolean = false,
    /** Wersja 5: VO2max z Health Connect (Samsung Health), ostatni pomiar dnia. */
    val vo2max: Double? = null,
)

@Entity(tableName = "nutrition_day")
data class NutritionDayEntity(
    @PrimaryKey val date: LocalDate,
    val kcal: Int,
    val proteinG: Double,
    val fatG: Double,
    val carbsG: Double,
    val updatedAt: Instant,
    /** Wpisane ręcznie. Synchronizacja nadpisze dzień tylko wtedy, gdy Fitatu zapisze do HC coś nowszego niż ten wpis. */
    val manual: Boolean = false,
)

/** Pojedynczy pomiar z wagi (waga albo tkanka tłuszczowa; HC trzyma je jako osobne rekordy). */
@Entity(tableName = "weigh_in", indices = [Index("date")])
data class WeighInEntity(
    @PrimaryKey val id: String,
    val time: Instant,
    val date: LocalDate,
    val weightKg: Double?,
    val bodyFatPct: Double?,
    val origin: String,
    /** Wersja 2: pełny skład ciała (JSON), np. ze zrzutu ekranu Xiaomi Home. */
    val composition: BodyComposition? = null,
)

@Entity(tableName = "check_in")
data class CheckInEntity(
    @PrimaryKey val date: LocalDate,
    val energy: Int,
    val mood: Int,
    val soreAreas: Set<BodyArea>,
    val hrvRmssd: Double?,
    val createdAt: Instant,
)

@Entity(tableName = "habit_log", primaryKeys = ["habitId", "date"])
data class HabitLogEntity(
    val habitId: String,
    val date: LocalDate,
    val value: Int,
)

/** „Dziś wolne” i alkohol (wersja 2). */
@Entity(tableName = "day_note")
data class DayNoteEntity(
    @PrimaryKey val date: LocalDate,
    val dayOff: Boolean,
    val alcoholDrinks: Int,
    val updatedAt: Instant,
)

/**
 * Seria z dziennika treningu (wersja 3). Sam trening to [ActivityEntity] o tym samym id (źródło WATCH_APP albo MANUAL),
 * więc liczy się do obciążenia i kcal jak każda aktywność.
 */
@Entity(tableName = "workout_set", primaryKeys = ["workoutId", "exercise", "setIndex"], indices = [Index("date")])
data class WorkoutSetEntity(
    val workoutId: String,
    val exercise: String,
    val setIndex: Int,
    val reps: Int,
    val weightKg: Double?,
    val rir: Int?,
    val date: LocalDate,
)

/** „Mecz odwołany” / „Personalny odwołany” na dany dzień. */
@Entity(tableName = "cancellation")
data class CancellationEntity(
    @PrimaryKey val date: LocalDate,
    val createdAt: Instant,
)

@Entity(tableName = "llm_usage", indices = [Index("month")])
data class LlmUsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** RRRR-MM */
    val month: String,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val costUsd: Double,
    val at: Instant,
)

/** Token Changes API i czas ostatniej synchronizacji. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val key: String,
    val value: String,
)

/** Wersja 5: bieg z trenerem (pełny wynik z zegarka jako JSON RunLog). Aktywność biegu ma ten sam id. */
@Entity(tableName = "run_log", indices = [androidx.room.Index("date")])
data class RunLogEntity(
    @PrimaryKey val id: String,
    val date: LocalDate,
    val startedAt: Long,
    val json: String,
)
