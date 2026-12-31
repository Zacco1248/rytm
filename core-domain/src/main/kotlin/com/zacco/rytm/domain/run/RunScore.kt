package com.zacco.rytm.domain.run

import kotlin.math.roundToInt

/** Skąd wartość: zmierzona przez Samsung Health czy policzona w Rytmie (szacunek). */
enum class MetricSource { SAMSUNG, ESTIMATE }

data class Vo2Max(val value: Double, val source: MetricSource)

/** Oceny po biegu: wykonanie planu, kontrola tętna i wydolność. */
data class RunScore(
    /** 0–100: jak dokładnie zrobiony plan (jak „Workout Execution Score” w Garminie). */
    val execution: Int,
    /** 0–100: ile biegu w spokojnym tętnie. Null bez tętna. */
    val hrControl: Int?,
    /** Metry na jedno uderzenie serca w biegu; rośnie razem z formą. */
    val metersPerBeat: Double?,
    /** VO2max oszacowany z tego biegu (ml/kg/min). */
    val vo2Estimate: Double?,
    /** Prognoza 5 km przy obecnym tempie spokojnego biegu (s). */
    val fiveKmSec: Int?,
)

object RunScoring {

    fun score(log: RunLog): RunScore {
        val hrMissing = log.hrCoverage?.let { it < RunLog.MIN_HR_COVERAGE } == true
        val hrControl = if (log.runAvgHr == null || log.runSec <= 0 || hrMissing) null else
            ((1 - log.hrHighSec.toDouble() / log.runSec).coerceIn(0.0, 1.0) * 100).roundToInt()
        val completion = log.completion * 100
        val walkPenalty = if (log.mode == RunMode.CONTINUOUS) (log.walkShare * 40).coerceAtMost(20.0) else 0.0
        val execution = if (hrControl == null) (completion - walkPenalty) else (completion * 0.6 + hrControl * 0.4 - walkPenalty)
        return RunScore(
            execution = execution.roundToInt().coerceIn(0, 100),
            hrControl = hrControl,
            metersPerBeat = metersPerBeat(log),
            vo2Estimate = vo2FromRun(log),
            fiveKmSec = log.runPaceSecPerKm?.let { it * 5 },
        )
    }

    /** Prędkość (m/min) ÷ tętno. Tylko z odcinków biegu na dworze (dystans na bieżni z zegarka jest przybliżony). */
    fun metersPerBeat(log: RunLog): Double? {
        val d = log.runDistanceM ?: return null
        val hr = log.runAvgHr ?: return null
        if (log.place != RunPlace.OUTDOOR || log.runSec < 300 || hr < 80) return null
        val speed = d / (log.runSec / 60.0)
        return ((speed / hr) * 100).roundToInt() / 100.0
    }

    /**
     * VO2max z biegu: koszt tlenowy biegu ze wzoru ACSM (3,5 + 0,2 × prędkość w m/min) do procentu rezerwy tętna
     * (Swain: %VO2R ≈ %HRR). Tylko przy co najmniej 8 min biegu na dworze i tętnie w 50–95% rezerwy.
     */
    fun vo2FromRun(log: RunLog): Double? {
        val d = log.runDistanceM ?: return null
        val hr = log.runAvgHr ?: return null
        val zones = log.zones ?: return null
        if (log.place != RunPlace.OUTDOOR || log.runSec < 8 * 60) return null
        val speed = d / (log.runSec / 60.0)
        if (speed < 100 || speed > 400) return null
        val pct = zones.reservePct(hr)
        if (pct < 0.5 || pct > 0.95) return null
        val vo2 = 3.5 + 0.2 * speed
        return ((3.5 + (vo2 - 3.5) / pct) * 10).roundToInt() / 10.0
    }

    /** Szacunek ze spoczynku (Uth i in.): 15,3 × tętno maks. ÷ spoczynkowe. Mniej dokładny niż z biegu. */
    fun vo2FromRest(maxHr: Int, restingHr: Int?): Double? =
        restingHr?.takeIf { it in 35..100 }?.let { ((15.3 * maxHr / it) * 10).roundToInt() / 10.0 }

    /**
     * VO2max do pokazania: z Samsung Health, gdy jest (Health Connect, ostatnie 30 dni), inaczej mediana szacunków
     * z ostatnich biegów, a bez biegów szacunek ze spoczynku.
     */
    fun vo2Max(samsung: Double?, logs: List<RunLog>, maxHr: Int, restingHr: Int?): Vo2Max? {
        if (samsung != null && samsung in 15.0..90.0) return Vo2Max(samsung, MetricSource.SAMSUNG)
        val fromRuns = logs.asReversed().mapNotNull { vo2FromRun(it) }.take(5).sorted()
        if (fromRuns.isNotEmpty()) return Vo2Max(fromRuns[fromRuns.size / 2], MetricSource.ESTIMATE)
        return vo2FromRest(maxHr, restingHr)?.let { Vo2Max(it, MetricSource.ESTIMATE) }
    }

    /** Udział biegu z tętnem ponad granicą „spokojnie” (0–1); null bez wiarygodnego tętna. */
    fun highShare(log: RunLog): Double? {
        if (log.runAvgHr == null || log.runSec < 120) return null
        if (log.hrCoverage?.let { it < RunLog.MIN_HR_COVERAGE } == true) return null
        return (log.hrHighSec.toDouble() / log.runSec).coerceIn(0.0, 1.0)
    }

    /** Jedna linia o biegu dla trenera AI, np. „Bieg krok 3 (ciągiem): 18 min biegu, 2,8 km, tempo 6:40, RPE 6”. */
    fun summary(log: RunLog): String {
        val s = score(log)
        val mode = if (log.mode == RunMode.CONTINUOUS) "ciągiem" else "odcinki"
        val parts = listOfNotNull(
            "${RunProgram.clock(log.runSec)} biegu",
            log.walkBreaks.takeIf { it > 0 }?.let { "marsz ${it}× ${RunProgram.clock(log.walkBreakSec)}" },
            log.distanceM?.let { String.format(java.util.Locale.ROOT, "%.1f km", it / 1000) },
            log.runPaceSecPerKm?.let { "tempo ${RunCoach.paceText(it)}/km" },
            log.avgHr?.let { "śr. tętno $it" },
            highShare(log)?.takeIf { it >= 0.2 }?.let { "tętno ponad granicą spokoju ${(it * 100).roundToInt()}% biegu" },
            log.rpe?.let { "RPE $it" },
            log.dataIssue?.let { "dane niepełne" },
            log.measuredBy?.let { "pomiary z $it" },
            "ocena ${s.execution}/100".takeIf { !log.external },
            if (log.withPartner) "z kimś" else null,
            if (log.place == RunPlace.TREADMILL) "bieżnia" else null,
            log.painAreas.takeIf { it.isNotEmpty() }?.let { "ból: " + it.joinToString { a -> a.name } },
        )
        val src = if (log.external) " (Samsung Health)" else ""
        return "${log.date} bieg krok ${log.step} ($mode)$src: " + parts.joinToString(", ")
    }

    /** Krótkie wnioski po biegu. */
    fun insights(log: RunLog, previous: RunLog?): List<String> = buildList {
        val s = score(log)
        log.dataIssue?.let { add("$it (np. przejęła je inna aplikacja): ocena tylko z czasu.") }
        log.measuredBy?.let { add("Dystans i tętno z $it, plan i odcinki z Rytmu.") }
        s.hrControl?.let { add(if (it >= 85) "Tętno spokojne przez $it% biegu. Tak trzymaj." else "Tętno ponad granicą przez ${100 - it}% biegu: następnym razem wolniej.") }
        if (log.walkBreaks > 0 && log.mode == RunMode.CONTINUOUS) add("Marsz: ${log.walkBreaks} × łącznie ${RunProgram.clock(log.walkBreakSec)}.")
        log.runPaceSecPerKm?.let { add("Tempo biegu ${RunCoach.paceText(it)} /km.") }
        val prevEff = previous?.let { metersPerBeat(it) }
        val eff = s.metersPerBeat
        if (eff != null && prevEff != null) {
            val change = (eff - prevEff) / prevEff
            when {
                change > 0.03 -> add("Wydolność w górę: więcej metrów na uderzenie serca niż ostatnio.")
                change < -0.05 -> add("Mniej metrów na uderzenie serca niż ostatnio: zmęczenie, upał albo wiatr?")
            }
        }
        if (log.pain.isNotEmpty()) add("Zgłoszony ból: Rytm cofnie krok i da wersję z marszem.")
    }
}
