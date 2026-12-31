package com.zacco.rytm.domain.coach

import com.zacco.rytm.domain.profile.Goal

import com.zacco.rytm.domain.habits.HabitAutoSource
import com.zacco.rytm.domain.habits.HabitLog
import com.zacco.rytm.domain.habits.HabitTracker
import com.zacco.rytm.domain.load.HrProfile
import com.zacco.rytm.domain.load.LoadCalculator
import com.zacco.rytm.domain.load.LoadSummary
import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.ActivityType
import com.zacco.rytm.domain.model.DayKind
import com.zacco.rytm.domain.model.Intensity
import com.zacco.rytm.domain.model.PlannedDay
import com.zacco.rytm.domain.nutrition.NutritionAnalyzer
import com.zacco.rytm.domain.planner.ExerciseLibrary
import com.zacco.rytm.domain.workout.Progression
import com.zacco.rytm.domain.workout.StrengthHistory
import com.zacco.rytm.domain.planner.PlanningContext
import com.zacco.rytm.domain.planner.WeekPlanner
import com.zacco.rytm.domain.readiness.CalibrationStatus
import com.zacco.rytm.domain.readiness.Readiness
import com.zacco.rytm.domain.readiness.ReadinessCalculator
import com.zacco.rytm.domain.readiness.ReadinessConfig
import com.zacco.rytm.domain.readiness.ReadinessInput
import com.zacco.rytm.domain.sleep.BedtimeAdvisor
import com.zacco.rytm.domain.time.RytmTime
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Składa ekrany z surowych danych: gotowość, obciążenie, plan, nawyki, sylwetka.
 * Czysta logika, więc ViewModel tylko mapuje wynik na UI.
 */
class CoachEngine(
    private val readinessConfig: ReadinessConfig = ReadinessConfig(),
) {
    /** Plan i ćwiczenia z profilu osoby (stałe sporty, dni siły, sprzęt, cel). */
    private fun plannerFor(data: CoachData) =
        WeekPlanner(data.profile.planner, ExerciseLibrary(data.profile.equipment, data.profile.goal, data.profile.focus, data.profile.mobility, data.profile.backCare))

    fun today(data: CoachData): TodaySnapshot {
        val load = load(data)
        val readiness = readiness(data, load)
        val run = run(data, readiness)
        val context = context(data, readiness, load, run)
        val deload = Recovery.deload(data.today, load, data.activities, data.profile.planner.planStart)
        val plan = planned(data, plannerFor(data).planDay(data.today, context), deload)
        val tomorrow = planned(data, plannerFor(data).planDay(data.today.plusDays(1), context), deload)
        val heavyToday = load.today >= HEAVY_DAY_MIN_LOAD && load.today >= load.chronicDailyAvg * HEAVY_DAY_FACTOR
        val night = data.metrics.firstOrNull { it.date == data.today }
        val steps = night?.steps
        val week = data.today.minusDays(BASELINE_DAYS)..data.today.minusDays(1)
        val previous = data.metrics.filter { it.date in week }
        val fromDay = night?.nightRestingHr == null && night?.dayRestingHr != null
        val trainingKcal = trainingKcal(data, data.today)
        val habitRows = habits(data, steps)

        return TodaySnapshot(
            date = data.today,
            readiness = readiness,
            baselineDays = restingHrHistory(data).size.coerceAtMost(CALIBRATION_DAYS),
            calibration = CalibrationStatus.of(data.today, data.metrics, data.checkIns, load, readinessConfig.minBaselineDays),
            checkIn = data.checkIns.firstOrNull { it.date == data.today },
            night = night,
            restingHrAvg = previous.mapNotNull { if (fromDay) it.dayRestingHr else it.nightRestingHr }
                .takeIf { it.isNotEmpty() }?.average(),
            restingHr = night?.nightRestingHr ?: night?.dayRestingHr,
            restingHrFromDay = fromDay,
            hrvAvg = data.checkIns.filter { it.date in week }.mapNotNull { it.hrvRmssd }.takeIf { it.isNotEmpty() }?.average(),
            plan = plan,
            tomorrow = tomorrow,
            load = load,
            bedtime = BedtimeAdvisor.suggest(data.profile.sleep, readiness.level, tomorrow.intensity, heavyToday),
            nutrition = data.nutrition.firstOrNull { it.date == data.today },
            nutritionTargets = data.profile.nutrition.withTraining(trainingKcal),
            trainingKcal = trainingKcal,
            trainingKcalFactor = data.profile.trainingKcalFactor,
            dayOff = data.dayNotes.any { it.date == data.today && it.dayOff },
            alcoholYesterday = alcoholOn(data, data.today.minusDays(1)),
            alcoholToday = alcoholOn(data, data.today),
            habits = habitRows.filter { it.due }.map { it.status },
            habitsAll = habitRows.map { it.status },
            steps = steps,
            lastSync = data.lastSync,
            setsToday = data.sets.filter { it.date == data.today },
            activitiesToday = data.activities.filter { it.localDate() == data.today }.sortedBy { it.start }
                .map { a -> if (a.kcal == null) a.copy(kcal = estimateKcal(a, data.profile.weightKg)) else a },
            planChanged = data.overrides.any { it.date == data.today.toString() },
            deload = deload,
            estimatedKcalIds = data.activities.filter { it.localDate() == data.today && it.kcal == null && it.durationMin > 0 }.map { it.id }.toSet(),
            backCare = backCareToday(data, plan),
            run = run,
        )
    }

    /**
     * Trener biegania: krok programu z historii biegów (Rytm i Samsung Health), progi tętna i wydolność.
     * Null, gdy bieganie nie jest wybrane w profilu i nie było jeszcze biegów z Rytmem.
     */
    fun run(data: CoachData, readiness: Readiness?): RunToday? {
        val inPlan = com.zacco.rytm.domain.planner.CardioKind.RUN in data.profile.planner.cardioKinds
        if (!inPlan && data.runs.isEmpty()) return null
        val rest = runRestingHr(data)
        val zones = com.zacco.rytm.domain.run.RunZones.of(data.profile.maxHr, rest)
        val external = data.activities.filter { com.zacco.rytm.domain.run.RunProgression.isExternalRun(it) }
        val ctx = com.zacco.rytm.domain.run.RunDayContext(
            today = data.today,
            readiness = readiness?.level,
            sore = data.checkIns.firstOrNull { it.date == data.today }?.soreAreas.orEmpty(),
            matchYesterday = matchBefore(data, data.today),
            backCare = data.profile.backCare,
        )
        // RPE wpisane później (zegarek „oceń trening”, telefon) trafia na aktywność, więc bierzemy je stamtąd.
        // Bieg nagrany też w Samsung Health: pomiary (dystans, tętno) z jego nagrania, plan i odcinki z Rytmu.
        val activityById = data.activities.associateBy { it.id }
        val runs = data.runs.map { r ->
            val a = activityById[r.id]
            val rated = if (r.rpe == null) r.copy(rpe = a?.rpe) else r
            com.zacco.rytm.domain.run.RunMerge.apply(rated, a, zones)
        }
        val distances = data.runDistances + external.mapNotNull { a -> a.distanceM?.let { a.id to it } }
        val progress = com.zacco.rytm.domain.run.RunProgression.progress(runs, external, distances, ctx, zones)
        val last = progress.lastRun?.takeIf { !it.external }
        val previous = runs.filter { last != null && it.startedAtMs < last.startedAtMs && !it.external }.maxByOrNull { it.startedAtMs }
        return RunToday(
            progress = progress,
            zones = zones,
            vo2max = com.zacco.rytm.domain.run.RunScoring.vo2Max(data.vo2max, runs, data.profile.maxHr, rest),
            lastScore = last?.let { com.zacco.rytm.domain.run.RunScoring.score(it) },
            lastInsights = last?.let { com.zacco.rytm.domain.run.RunScoring.insights(it, previous) }.orEmpty(),
            inPlan = inPlan,
            treadmill = data.profile.planner.treadmill,
        )
    }

    /** Tętno spoczynkowe do stref biegu: mediana z ostatnich 14 dni (noc, a gdy brak, dzień). */
    private fun runRestingHr(data: CoachData): Int? =
        restingHrHistory(data).sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

    /** Plan z reguł z progresją, a gdy dzień zmieniono w rozmowie z trenerem: wersja z rozmowy (już z ciężarami). */
    private fun planned(data: CoachData, day: PlannedDay, deload: Deload?): PlannedDay {
        data.overrides.lastOrNull { it.date == day.date.toString() }?.let { return it.applyTo(day) }
        // Zatwierdzony plan od trenera AI uwzględnia już cele i zastoje; inaczej dostrajają je reguły.
        val base = data.weekPlans.firstNotNullOfOrNull { it.applyTo(day) } ?: StrengthTuning.apply(day, goalProgress(data), data.sets, data.today)
        var d = withProgression(data, base)
        if (deload != null && day.date.with(DayOfWeek.MONDAY) == data.today.with(DayOfWeek.MONDAY)) {
            d = Recovery.applyDeload(d, deload, data.profile.equipment.stepKg)
        }
        val sore = data.checkIns.firstOrNull { it.date == day.date }?.soreAreas.orEmpty()
        if (data.profile.backCare && d.kind == DayKind.STRENGTH) {
            d.workout?.let { w -> d = d.copy(workout = w.copy(exercises = BackCare.adjust(w.exercises))) }
        }
        d = BackCare.annotate(d, data.profile.backCare, sore, matchBefore(data, day.date))
        return Recovery.avoidSore(d, sore)
    }

    /** Czy dzień wcześniej był mecz: z zegarka albo ze stałego sportu w profilu (zegarek nie zawsze rozpozna grę). */
    private fun matchBefore(data: CoachData, date: LocalDate): Boolean {
        val y = date.minusDays(1)
        return data.profile.planner.fixedSports.containsKey(y.dayOfWeek) ||
            data.activities.any { it.localDate() == y && it.isMatch }
    }

    /** Zestaw na lędźwie do pokazania na ekranie „Dziś” (null: nic). */
    fun backCareToday(data: CoachData, plan: PlannedDay): com.zacco.rytm.domain.model.StrengthWorkout? {
        val sore = data.checkIns.firstOrNull { it.date == data.today }?.soreAreas.orEmpty()
        return BackCare.suggestion(data.profile.backCare, plan, sore, matchBefore(data, data.today))
    }

    private fun goalProgress(data: CoachData) =
        data.profile.goals.map { com.zacco.rytm.domain.goals.Goals.progress(it, data.today, data.weighIns, data.sets, data.activities) }

    /** Ciężar i powtórzenia sesji siłowej z dziennika serii (mobilność i obwód zostają bez zmian). */
    private fun withProgression(data: CoachData, day: PlannedDay): PlannedDay {
        val w = day.workout ?: return day
        if (day.kind != DayKind.STRENGTH) return day
        return day.copy(workout = Progression(data.profile.equipment, day.date).apply(w, data.sets))
    }

    fun week(data: CoachData): WeekSnapshot {
        val load = load(data)
        val readiness = readiness(data, load)
        val context = context(data, readiness, load)
        val monday = data.today.with(DayOfWeek.MONDAY)
        val deload = Recovery.deload(data.today, load, data.activities, data.profile.planner.planStart)
        val plan = plannerFor(data).planWeek(data.today, context).map { d ->
            val fromPlan = data.weekPlans.firstNotNullOfOrNull { it.applyTo(d) } ?: d
            data.overrides.lastOrNull { it.date == d.date.toString() }?.applyTo(d)
                ?: deload?.let { Recovery.applyDeload(fromPlan, it, data.profile.equipment.stepKg) } ?: fromPlan
        }
        val hr = hrProfile(data)

        val days = plan.map { day ->
            val acts = data.activities.filter { it.localDate() == day.date }.sortedBy { it.start }
            val byType = acts.groupBy { it.type }
                .mapValues { (_, list) -> list.sumOf { LoadCalculator.effectiveLoad(it, hr) ?: 0 } }
                .filterValues { it > 0 }
            WeekDay(
                plan = day,
                activities = acts,
                actualLoad = byType.values.sum(),
                plannedLoad = if (day.date >= data.today) estimatePlannedLoad(day) else 0,
                loadByType = byType,
                cancelled = day.date in data.cancelled,
                dayOff = data.dayNotes.any { it.date == day.date && it.dayOff },
                missed = day.date < data.today && acts.isEmpty() && day.kind in PLANNED_TRAINING &&
                    day.date !in data.cancelled,
            )
        }
        val strengthDone = data.activities.count {
            it.localDate() in monday..monday.plusDays(6) &&
                (it.type == ActivityType.STRENGTH || it.type == ActivityType.PERSONAL_TRAINING)
        }
        return WeekSnapshot(monday, data.today, days, load, strengthDone, data.profile.planner.minStrengthSessionsPerWeek, deload)
    }

    fun body(data: CoachData, days: Long = 28): BodySnapshot {
        val from = data.today.minusDays(days - 1)
        val range = from..data.today
        val weighIns = data.weighIns.filter { it.date in range && it.weightKg != null }
            .sortedBy { it.date }
            .map { it.date to it.weightKg!! }
        val avg = generateSequence(from) { it.plusDays(1) }.takeWhile { it <= data.today }
            .mapNotNull { d -> NutritionAnalyzer.weightAvg7(data.weighIns, d)?.let { d to it } }
            .toList()
        val current = NutritionAnalyzer.weightAvg7(data.weighIns, data.today)
        val twoWeeksAgo = NutritionAnalyzer.weightAvg7(data.weighIns, data.today.minusDays(14))
        val kgPerWeek = if (current != null && twoWeeksAgo != null) (current - twoWeeksAgo) / 2 else null

        val nutrition = data.nutrition.filter { it.date in range }.sortedBy { it.date }
        val target = data.profile.nutrition.proteinG
        return BodySnapshot(
            from = from,
            to = data.today,
            weighIns = weighIns,
            weightAvg7 = avg,
            currentAvg7 = current,
            kgPerWeek = kgPerWeek,
            pace = paceOf(kgPerWeek, data.profile.goal, current ?: data.profile.weightKg),
            goal = data.profile.goal,
            protein = nutrition.map { it.date to it.proteinG },
            proteinTargetG = target,
            proteinDaysInTarget = nutrition.count { n ->
                n.proteinG >= data.profile.nutrition.withTraining(trainingKcal(data, n.date)).proteinG * PROTEIN_IN_TARGET
            },
            avgKcal = nutrition.takeIf { it.isNotEmpty() }?.map { it.kcal }?.average()?.toInt(),
            latestBodyFatPct = data.weighIns.filter { it.bodyFatPct != null }.maxByOrNull { it.date }?.bodyFatPct,
            latestComposition = data.weighIns.filter { it.composition?.isEmpty == false }.maxByOrNull { it.date },
            weekReport = NutritionAnalyzer.weekly(
                weekEnd = data.today,
                nutrition = data.nutrition,
                body = data.weighIns,
                strengthTrend = StrengthHistory.trend(data.sets, data.today),
                targets = data.profile.nutrition,
            ),
            strength = StrengthHistory.latest(data.sets),
            macros = nutrition.map { MacroDay(it, data.profile.nutrition.withTraining(trainingKcal(data, it.date))) },
            kcalAdjust = data.profile.kcalAdjust,
            kcalNextReview = data.profile.kcalReviewedOn?.plusDays(com.zacco.rytm.domain.nutrition.KcalAdjuster.PERIOD_DAYS),
            goals = data.profile.goals.map { com.zacco.rytm.domain.goals.Goals.progress(it, data.today, data.weighIns, data.sets, data.activities) },
        )
    }

    // --- składanie ---

    fun load(data: CoachData): LoadSummary =
        LoadCalculator.summary(LoadCalculator.dailyLoads(data.activities, hrProfile(data)), data.today)

    fun readiness(data: CoachData, load: LoadSummary = load(data)): Readiness {
        val night = data.metrics.firstOrNull { it.date == data.today }
        val previous = data.metrics.filter { it.date < data.today && it.date >= data.today.minusDays(BASELINE_DAYS) }
        // Baseline tętna i HRV: 7 najnowszych pomiarów z 14 dni, żeby noce na ładowarce nie trzymały kalibracji w nieskończoność.
        val window = data.metrics.filter { it.date < data.today && it.date >= data.today.minusDays(CALIBRATION_DAYS.toLong()) }
            .sortedByDescending { it.date }
        val checkIn = data.checkIns.firstOrNull { it.date == data.today }
        val hrvHistory = data.checkIns
            .filter { it.date < data.today && it.date >= data.today.minusDays(CALIBRATION_DAYS.toLong()) }
            .sortedByDescending { it.date }
            .mapNotNull { it.hrvRmssd }
            .take(BASELINE_DAYS.toInt())
        val input = ReadinessInput(
            date = data.today,
            sleepMin = night?.sleepMin,
            sleepStart = night?.sleepStart,
            previousSleepStarts = previous.mapNotNull { it.sleepStart },
            nightRestingHr = night?.nightRestingHr,
            restingHrBaseline = window.mapNotNull { it.nightRestingHr }.take(BASELINE_DAYS.toInt()),
            dayRestingHr = night?.dayRestingHr,
            dayRestingHrBaseline = window.mapNotNull { it.dayRestingHr }.take(BASELINE_DAYS.toInt()),
            alcoholDrinks = alcoholOn(data, data.today.minusDays(1)),
            hrvRmssd = checkIn?.hrvRmssd,
            hrvBaseline = hrvHistory,
            checkIn = checkIn,
            load = load,
        )
        return ReadinessCalculator.compute(input, readinessConfig)
    }

    private fun context(data: CoachData, readiness: Readiness, load: LoadSummary, run: RunToday? = run(data, readiness)) = PlanningContext(
        today = data.today,
        readiness = readiness,
        load = load,
        activities = data.activities.filter { it.localDate() >= data.today.with(DayOfWeek.MONDAY).minusWeeks(1) },
        cancelled = data.cancelled,
        daysOff = data.dayNotes.filter { it.dayOff }.map { it.date }.toSet(),
        hardSessions = com.zacco.rytm.domain.planner.HardSessions.find(data.activities, data.today, hrProfile(data)),
        run = run?.takeIf { it.inPlan }?.progress,
    )

    /**
     * Kcal z treningów doliczane do celu dnia: [UserProfile.trainingKcalFactor] × kcal z zegarka, bez spacerów.
     * Po wysiłku od [LONG_SESSION_MIN] min [CARRY_OVER] tej puli przechodzi na następny dzień (uzupełnianie glikogenu, apetyt).
     */
    fun trainingKcal(data: CoachData, date: LocalDate): Int {
        fun kcalOf(a: Activity) = (a.kcal ?: estimateKcal(a, data.profile.weightKg) ?: 0) * data.profile.trainingKcalFactor
        fun share(a: Activity, nextDay: Boolean): Double {
            if (a.durationMin < LONG_SESSION_MIN) return if (nextDay) 0.0 else 1.0
            return if (nextDay) CARRY_OVER else 1 - CARRY_OVER
        }
        val counted = data.activities.filter { it.type != ActivityType.WALK }
        val own = counted.filter { it.localDate() == date }.sumOf { kcalOf(it) * share(it, nextDay = false) }
        val carried = counted.filter { it.localDate() == date.minusDays(1) }.sumOf { kcalOf(it) * share(it, nextDay = true) }
        return (own + carried).roundToInt()
    }

    private fun alcoholOn(data: CoachData, date: LocalDate): Int =
        data.dayNotes.filter { it.date == date }.sumOf { it.alcoholDrinks }

    private fun habits(data: CoachData, steps: Int?): List<HabitRow> {
        // Wpisy automatyczne (kroki, mobilność) wyliczamy z danych, żeby nie dublować ich w bazie.
        val mobilityByDay = data.activities.filter { it.type == ActivityType.MOBILITY }
            .groupBy { it.localDate() }.mapValues { (_, list) -> list.sumOf { it.durationMin } }
        val autoLogs = data.habits.filter { it.autoSource != null }.flatMap { habit ->
            when (habit.autoSource) {
                HabitAutoSource.STEPS -> data.metrics.mapNotNull { m -> HabitTracker.autoLog(habit, m.date, m.steps) }
                else -> mobilityByDay.mapNotNull { (d, min) -> HabitTracker.autoLog(habit, d, null, min) }
            }
        }
        val logs: List<HabitLog> = data.habitLogs + autoLogs
        val monday = data.today.with(java.time.DayOfWeek.MONDAY)
        return data.habits.map { habit ->
            val value = if (habit.autoSource == HabitAutoSource.STEPS) steps else
                logs.filter { it.habitId == habit.id && it.date == data.today }.maxOfOrNull { it.value }
            val week = (0L until 7L).map { monday.plusDays(it) }.map { d ->
                when {
                    d.isAfter(data.today) || !HabitTracker.isScheduledOn(habit, d) -> null
                    d == data.today -> HabitTracker.isDone(habit, value)
                    else -> HabitTracker.isDone(habit, logs.filter { it.habitId == habit.id && it.date == d }.maxOfOrNull { it.value })
                }
            }
            val ws = HabitTracker.weekStatus(habit, data.today, logs)
            HabitRow(
                status = HabitStatus(
                    habit, value, HabitTracker.isDone(habit, value), HabitTracker.streak(habit, logs, data.today),
                    week = week, weekDone = ws.done, weekRequired = ws.required,
                ),
                due = HabitTracker.isDueOn(habit, data.today, logs),
            )
        }
    }

    private data class HabitRow(val status: HabitStatus, val due: Boolean)

    private fun restingHrHistory(data: CoachData): List<Int> =
        data.metrics.filter { it.date < data.today && it.date >= data.today.minusDays(CALIBRATION_DAYS.toLong()) }
            .mapNotNull { it.nightRestingHr ?: it.dayRestingHr }

    private fun hrProfile(data: CoachData): HrProfile {
        val rest = data.metrics.mapNotNull { it.nightRestingHr }.sorted()
            .let { if (it.isEmpty()) DEFAULT_RESTING_HR else it[it.size / 2] }
        return HrProfile(maxHr = data.profile.maxHr, restingHr = rest.coerceAtMost(data.profile.maxHr - 1))
    }

    private fun Activity.localDate(): LocalDate = start.atZone(RytmTime.zone).toLocalDate()

    companion object {
        const val CALIBRATION_DAYS = 14
        private const val BASELINE_DAYS = 7L
        private const val DEFAULT_RESTING_HR = 60
        private const val HEAVY_DAY_MIN_LOAD = 300
        private const val HEAVY_DAY_FACTOR = 1.5
        private const val PROTEIN_IN_TARGET = 0.95
        /** Od tylu minut część kcal z treningu przechodzi na następny dzień. */
        const val LONG_SESSION_MIN = 90
        const val CARRY_OVER = 0.25
        private val PLANNED_TRAINING = setOf(DayKind.STRENGTH, DayKind.PERSONAL_TRAINING, DayKind.FIXED_SPORT, DayKind.CARDIO)

        /** Przybliżone sRPE dnia z planu: typowy czas × typowe RPE dla intensywności. */
        fun estimatePlannedLoad(day: PlannedDay): Int {
            val rpe = when (day.intensity) {
                Intensity.LOW -> 3
                Intensity.MODERATE -> 5
                Intensity.HIGH -> 7
            }
            val minutes = when (day.kind) {
                DayKind.FIXED_SPORT -> 90
                DayKind.PERSONAL_TRAINING, DayKind.STRENGTH -> 60
                DayKind.MOBILITY -> 25
                DayKind.FLEX -> 45
                DayKind.CARDIO -> day.cardio?.minutes ?: 45
                DayKind.REST -> 0
            }
            return rpe * minutes
        }

        /**
         * Tempo zmiany wagi względem celu. Redukcja: zdrowo do ok. 1% masy tygodniowo w dół; masa: do 0,5% w górę;
         * pozostałe cele: waga ma mniej więcej stać.
         */
        /**
         * Szacunek kcal ponad spoczynek, gdy zegarek ich nie podał (ręczny wpis, opaska bez kcal):
         * MET z RPE (RPE 5 ≈ 4,5 MET, RPE 8 ≈ 6,3 MET; bez RPE 4 MET, spacer 3,5 MET) × waga × czas.
         */
        fun estimateKcal(a: Activity, weightKg: Double): Int? {
            if (a.durationMin <= 0) return null
            val met = when {
                a.type == ActivityType.WALK -> 3.5
                a.rpe != null -> 1.5 + 0.6 * a.rpe.coerceIn(1, 10)
                else -> 4.0
            }
            return ((met - 1) * weightKg * a.durationMin / 60.0).roundToInt()
        }

        fun paceOf(kgPerWeek: Double?, goal: Goal = Goal.RECOMP, weightKg: Double = 80.0): WeightPace {
            if (kgPerWeek == null) return WeightPace.UNKNOWN
            val pct = kgPerWeek / weightKg * 100
            return when (goal) {
                Goal.FAT_LOSS -> when {
                    pct < -1.0 -> WeightPace.TOO_FAST
                    kgPerWeek > 0.1 -> WeightPace.GAINING
                    kgPerWeek > -0.1 -> WeightPace.STALLED
                    else -> WeightPace.OK
                }
                Goal.MUSCLE_GAIN -> when {
                    pct > 0.5 -> WeightPace.TOO_FAST_UP
                    kgPerWeek < -0.2 -> WeightPace.TOO_FAST
                    kgPerWeek < 0.05 -> WeightPace.STALLED
                    else -> WeightPace.OK
                }
                else -> when {
                    kgPerWeek < -0.5 -> WeightPace.TOO_FAST
                    kgPerWeek > 0.2 -> WeightPace.GAINING
                    else -> WeightPace.OK
                }
            }
        }
    }
}
