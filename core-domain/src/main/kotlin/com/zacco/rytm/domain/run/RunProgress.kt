package com.zacco.rytm.domain.run

import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.model.Source
import com.zacco.rytm.domain.readiness.ReadinessLevel
import com.zacco.rytm.domain.time.RytmTime
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Co wiemy o dniu, żeby dobrać wersję biegu. */
data class RunDayContext(
    val today: LocalDate,
    val readiness: ReadinessLevel? = null,
    val sore: Set<BodyArea> = emptySet(),
    /** Wczoraj mecz (siatkówka, squash). */
    val matchYesterday: Boolean = false,
    /** „Dbam o lędźwie” w profilu. */
    val backCare: Boolean = false,
)

/** Jak poszedł bieg i co to znaczy dla programu. */
enum class RunVerdict { ADVANCE, REPEAT, STEP_BACK }

data class RunProgress(
    /** Krok, który teraz do zrobienia (1..[RunProgram.totalSteps]). */
    val step: Int,
    val suggestedMode: RunMode,
    val continuous: RunSessionPlan,
    val intervals: RunSessionPlan,
    /** Dlaczego taki krok i wersja; krótkie zdania po polsku. */
    val reasons: List<String>,
    val runsDone: Int,
    val lastRun: RunLog?,
    val lastVerdict: RunVerdict?,
    val goalReached: Boolean,
    /** Najdłuższy bieg ciągiem (m) w odcinku biegu bez przerw. */
    val bestContinuousM: Double?,
    val daysSinceLast: Int?,
    /** Wczoraj był bieg: dziś lepiej przerwa od biegania. */
    val ranYesterday: Boolean,
    /** Spokojne tempo z ostatnich biegów (s/km) do podpowiedzi „za szybko”. */
    val easyPaceSecPerKm: Int?,
) {
    val suggested: RunSessionPlan get() = if (suggestedMode == RunMode.CONTINUOUS) continuous else intervals
}

/**
 * Postęp programu liczony z historii biegów, bez osobnego stanu: kolejny krok po zaliczonym biegu,
 * powtórka po ciężkim, krok w tył po bólu albo dłuższej przerwie. Opuszczony dzień niczego nie psuje.
 */
object RunProgression {

    /** Bolesne partie, przy których cofamy krok. Ogólne zakwasy ud po pierwszych biegach nie liczą się do bólu. */
    private val PAIN = setOf(BodyArea.LOWER_BACK, BodyArea.KNEES, BodyArea.CALVES, BodyArea.ANKLES)

    /** Ponad połowa biegu ponad granicą spokojnego tętna to bieg za mocny. */
    const val TOO_HARD_SHARE = 0.5

    fun verdict(log: RunLog): RunVerdict {
        val pain = log.painAreas.any { it in PAIN }
        val rpe = log.rpe
        return when {
            pain -> RunVerdict.STEP_BACK
            rpe != null && rpe >= 8 -> RunVerdict.STEP_BACK
            // Krótszy bieg z Samsung Health to zwykle po prostu krótsze wyjście, a nie przerwany trening.
            log.completion < 0.75 && !log.external -> RunVerdict.STEP_BACK
            rpe == 7 -> RunVerdict.REPEAT
            // Za szybko: większość biegu ponad granicą spokojnego tętna, więc ten krok jeszcze raz, wolniej.
            (RunScoring.highShare(log) ?: 0.0) > TOO_HARD_SHARE -> RunVerdict.REPEAT
            log.completion < 0.9 -> RunVerdict.REPEAT
            log.mode == RunMode.CONTINUOUS && !log.external && log.walkShare > 0.25 -> RunVerdict.REPEAT
            else -> RunVerdict.ADVANCE
        }
    }

    /** Ocena biegu z Samsung Health: tylko czas (z rozgrzewką i schłodzeniem) i RPE, jeśli podano. */
    fun externalLog(a: Activity, step: Int, distanceM: Double?): RunLog {
        val plan = RunProgram.session(step, RunMode.CONTINUOUS)
        val runSec = (a.durationMin * 60 - RunProgram.WARMUP_SEC - RunProgram.COOLDOWN_SEC).coerceAtLeast(a.durationMin * 30)
        val start = a.start.toEpochMilli()
        return RunLog(
            id = a.id,
            startedAtMs = start,
            endedAtMs = start + a.durationMin * 60_000L,
            step = step,
            mode = RunMode.CONTINUOUS,
            place = RunPlace.OUTDOOR,
            plannedRunSec = plan.runSec,
            runSec = runSec,
            movingSec = a.durationMin * 60,
            distanceM = distanceM,
            targetDistanceM = plan.targetDistanceM,
            bodyDistanceM = distanceM,
            avgHr = a.avgHr,
            kcal = a.kcal,
            rpe = a.rpe,
            external = true,
        )
    }

    /** Bieg z Samsung Health, którego nie prowadził Rytm (deduplikacja zostawia go tylko wtedy). */
    fun isExternalRun(a: Activity): Boolean =
        a.source == Source.HEALTH_CONNECT && a.notes?.let { n -> RUN_TITLES.any { n.startsWith(it, ignoreCase = true) } } == true

    val RUN_TITLES = listOf("Bieg", "Running", "Run")

    fun progress(
        logs: List<RunLog>,
        externalRuns: List<Activity> = emptyList(),
        externalDistanceM: Map<String, Double> = emptyMap(),
        ctx: RunDayContext,
        zones: RunZones? = null,
    ): RunProgress {
        val own = logs.filter { it.date <= ctx.today }
        val ownIds = own.map { it.id }.toSet()
        // Każdy bieg z Samsung Health oceniamy na kroku aktualnym w chwili biegu.
        data class Item(val start: Long, val log: RunLog?, val external: Activity?)
        val items = (own.map { Item(it.startedAtMs, it, null) } +
            externalRuns.filter { it.id !in ownIds && it.start.atZone(RytmTime.zone).toLocalDate() <= ctx.today }
                .map { Item(it.start.toEpochMilli(), null, it) })
            .sortedBy { it.start }

        var step = 1
        var last: RunLog? = null
        var lastVerdict: RunVerdict? = null
        var goal = false
        val all = mutableListOf<RunLog>()
        for (item in items) {
            val date = java.time.Instant.ofEpochMilli(item.start).atZone(RytmTime.zone).toLocalDate()
            last?.let { step = afterGap(step, ChronoUnit.DAYS.between(it.date, date).toInt()) }
            val log = item.log ?: externalLog(item.external!!, step, externalDistanceM[item.external.id])
            val v = verdict(log)
            step = when (v) {
                RunVerdict.ADVANCE -> log.step + 1
                RunVerdict.REPEAT -> log.step
                RunVerdict.STEP_BACK -> log.step - 1
            }.coerceIn(1, RunProgram.totalSteps)
            if (reachedGoal(log)) goal = true
            last = log
            lastVerdict = v
            all += log
        }
        val gap = last?.let { ChronoUnit.DAYS.between(it.date, ctx.today).toInt() }
        val beforeGap = step
        if (gap != null) step = afterGap(step, gap)

        val reasons = mutableListOf<String>()
        if (last != null && lastVerdict != null) reasons += verdictText(lastVerdict, last)
        if (gap != null && step < beforeGap) reasons += "Przerwa $gap dni: krok w tył, żeby wrócić bez kontuzji."
        if (last == null) reasons += "Pierwszy bieg: krótko i bardzo spokojnie, ten bieg pokaże, od czego zacząć."

        var mode = RunMode.CONTINUOUS
        val lowerBack = BodyArea.LOWER_BACK in ctx.sore
        when {
            lowerBack -> {
                mode = RunMode.INTERVALS
                reasons += "Bolą lędźwie: wersja z marszem. Jeśli ból rośnie w biegu, zostań przy szybkim marszu."
            }
            last != null && last.painAreas.any { it in PAIN } -> {
                mode = RunMode.INTERVALS
                reasons += "Ostatnio coś bolało: dziś z przerwami na marsz."
            }
            ctx.matchYesterday && ctx.backCare -> {
                mode = RunMode.INTERVALS
                reasons += "Wczoraj mecz: dziś z marszem, płasko i bez zbiegów, lędźwie dziękują."
            }
            ctx.readiness == ReadinessLevel.LOW || ctx.readiness == ReadinessLevel.MODERATE && lastVerdict == RunVerdict.REPEAT -> {
                mode = RunMode.INTERVALS
                reasons += "Niższa gotowość: łatwiejsza wersja tego samego kroku."
            }
            last != null && ((last.rpe ?: 0) >= 8 || (RunScoring.highShare(last) ?: 0.0) > TOO_HARD_SHARE) -> {
                mode = RunMode.INTERVALS
                val share = RunScoring.highShare(last)?.takeIf { it > TOO_HARD_SHARE }
                reasons += if (share != null) {
                    "Ostatnio tętno ponad granicą przez ${(share * 100).toInt()}% biegu: dziś z marszem i dużo wolniej, tak żeby dało się rozmawiać."
                } else {
                    "Ostatni bieg był bardzo ciężki: dziś z przerwami na marsz i wolniej."
                }
            }
            last != null && !last.external && last.mode == RunMode.CONTINUOUS && last.walkShare > 0.3 -> {
                mode = RunMode.INTERVALS
                reasons += "Ostatnio dużo marszu w biegu: planowane przerwy pomogą równo rozłożyć siły."
            }
        }
        val ranYesterday = last?.date == ctx.today.minusDays(1)
        if (ranYesterday) reasons += "Wczoraj bieg: najlepiej dziś przerwa od biegania, ścięgna i łydki potrzebują dnia."
        if (goal) reasons += "5 km już za Tobą. Możesz utrzymywać formę albo wybrać kolejny cel."

        return RunProgress(
            step = step,
            suggestedMode = mode,
            continuous = RunProgram.session(step, RunMode.CONTINUOUS),
            intervals = RunProgram.session(step, RunMode.INTERVALS),
            reasons = reasons,
            runsDone = all.size,
            lastRun = last,
            lastVerdict = lastVerdict,
            goalReached = goal,
            bestContinuousM = all.filter { !it.external && it.walkBreaks == 0 && it.mode == RunMode.CONTINUOUS }.mapNotNull { it.runDistanceM }.maxOrNull(),
            daysSinceLast = gap,
            ranYesterday = ranYesterday,
            easyPaceSecPerKm = easyPace(all, zones),
        )
    }

    /** Ponad tydzień przerwy: krok w tył, ponad dwa tygodnie: dwa, ponad miesiąc: od połowy. */
    fun afterGap(step: Int, days: Int): Int = when {
        days > 30 -> (step / 2).coerceAtLeast(1)
        days > 14 -> (step - 2).coerceAtLeast(1)
        days > 7 -> (step - 1).coerceAtLeast(1)
        else -> step
    }

    fun reachedGoal(log: RunLog): Boolean {
        val d = if (log.external) log.distanceM else log.bodyDistanceM ?: log.runDistanceM
        return d != null && d >= RunProgram.GOAL_DISTANCE_M && (log.external || log.walkShare < 0.1)
    }

    /** Mediana tempa z ostatnich biegów na dworze, w których tętno było spokojne. */
    fun easyPace(logs: List<RunLog>, zones: RunZones?): Int? {
        val paces = logs.asReversed()
            .filter { !it.external && it.place == RunPlace.OUTDOOR }
            .filter { l -> val top = (zones ?: l.zones)?.easyTop; top == null || (l.runAvgHr ?: 0) <= top + 3 }
            .mapNotNull { it.runPaceSecPerKm }
            .filter { it in 240..720 }
            .take(5)
            .sorted()
        return paces.getOrNull(paces.size / 2)
    }

    private fun verdictText(v: RunVerdict, log: RunLog): String {
        val done = "Ostatni bieg (krok ${log.step})"
        // Z kroku 1 nie ma gdzie się cofać: zostajemy, a łatwiej robi się wersją z marszem.
        if (v == RunVerdict.STEP_BACK && log.step == 1) {
            return when {
                log.painAreas.isNotEmpty() -> "Po ostatnim biegu coś bolało: zostajemy przy kroku 1."
                (log.rpe ?: 0) >= 8 -> "$done był za ciężki (RPE ${log.rpe}): zostajemy przy kroku 1, wolniej."
                else -> "$done przerwany wcześnie: zostajemy przy kroku 1."
            }
        }
        return when (v) {
            RunVerdict.ADVANCE -> "$done zaliczony: dziś krok dalej."
            RunVerdict.REPEAT -> when {
                (RunScoring.highShare(log) ?: 0.0) > TOO_HARD_SHARE && log.rpe != 7 ->
                    "$done za szybko (tętno ponad granicą przez ${((RunScoring.highShare(log) ?: 0.0) * 100).toInt()}% biegu): dziś powtórka, wolniej."
                log.rpe == 7 -> "$done był dość ciężki (RPE 7): dziś powtórka."
                log.walkShare > 0.25 && log.mode == RunMode.CONTINUOUS -> "$done: sporo marszu, dziś powtórka tego kroku."
                else -> "$done nie do końca: dziś powtórka."
            }
            RunVerdict.STEP_BACK -> when {
                log.painAreas.isNotEmpty() -> "Po ostatnim biegu coś bolało: krok w tył."
                (log.rpe ?: 0) >= 8 -> "$done był za ciężki (RPE ${log.rpe}): krok w tył."
                else -> "$done przerwany wcześnie: krok w tył."
            }
        }
    }
}
