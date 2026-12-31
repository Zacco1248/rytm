package com.zacco.rytm.domain.run

import kotlinx.serialization.Serializable
import java.util.Locale

/** Jak prowadzić bieg. */
@Serializable
enum class RunMode {
    /** Bieg ciągiem bardzo wolno; marsz tylko wtedy, gdy tętno za długo jest za wysokie (albo na żądanie). */
    CONTINUOUS,

    /** Stałe odcinki bieg / marsz: łatwiejsza wersja tego samego kroku. */
    INTERVALS,
}

@Serializable
enum class RunPlace { OUTDOOR, TREADMILL }

@Serializable
enum class SegmentKind { WARMUP, RUN, WALK, COOLDOWN }

/** Odcinek biegu. [durationSec] liczony czasem ruchu (stanie na światłach go nie zjada). */
@Serializable
data class RunSegment(val kind: SegmentKind, val durationSec: Int) {
    val isRun: Boolean get() = kind == SegmentKind.RUN
}

/**
 * Jeden krok programu w obu wersjach. Krok to „ile biegu w jednym treningu”; zaliczony krok daje następny.
 * [continuousRunMin] null: krok docelowy, biegniemy do [targetDistanceM].
 */
data class RunStep(
    val number: Int,
    val continuousRunMin: Int?,
    /** Wersja z odcinkami: powtórzenia × bieg (s) / marsz (s). */
    val repeats: Int,
    val runSec: Int,
    val walkSec: Int,
    val targetDistanceM: Int? = null,
)

/** Gotowy plan jednego biegu, w trybie i miejscu, które wybrano. */
@Serializable
data class RunSessionPlan(
    val step: Int,
    val totalSteps: Int,
    val mode: RunMode,
    val title: String,
    val segments: List<RunSegment>,
    /** Cel dystansu (krok docelowy 5 km); wtedy ostatni odcinek biegu trwa do jego osiągnięcia. */
    val targetDistanceM: Int? = null,
) {
    val runSec: Int get() = segments.filter { it.isRun }.sumOf { it.durationSec }
    val totalSec: Int get() = segments.sumOf { it.durationSec }
    val totalMin: Int get() = (totalSec + 59) / 60
}

/**
 * Program „Do 5 km”. Postęp liczy się zaliczonymi biegami, nie tygodniami, bo treningi bywają nieregularne.
 * Od 12 min biegu do 5 km bez zatrzymania w 11 krokach; przy 3 biegach w tygodniu i kilku powtórkach to ok. miesiąc.
 * Wersja z odcinkami ma podobną ilość biegu, ale z planowanymi przerwami na marsz.
 */
object RunProgram {

    const val GOAL_DISTANCE_M = 5_000
    const val WARMUP_SEC = 5 * 60
    const val COOLDOWN_SEC = 5 * 60

    val steps: List<RunStep> = listOf(
        RunStep(1, 12, 6, 60, 120),
        RunStep(2, 15, 6, 90, 90),
        RunStep(3, 18, 6, 120, 90),
        RunStep(4, 20, 5, 180, 90),
        RunStep(5, 22, 4, 240, 90),
        RunStep(6, 25, 4, 300, 90),
        RunStep(7, 28, 3, 420, 90),
        RunStep(8, 30, 3, 480, 60),
        RunStep(9, 32, 2, 720, 60),
        RunStep(10, 35, 2, 900, 60),
        RunStep(11, null, 2, 1080, 60, targetDistanceM = GOAL_DISTANCE_M),
    )

    val totalSteps: Int get() = steps.size

    fun step(number: Int): RunStep = steps[(number.coerceIn(1, steps.size)) - 1]

    fun session(stepNumber: Int, mode: RunMode): RunSessionPlan {
        val s = step(stepNumber)
        val warm = RunSegment(SegmentKind.WARMUP, WARMUP_SEC)
        val cool = RunSegment(SegmentKind.COOLDOWN, COOLDOWN_SEC)
        val body = when (mode) {
            RunMode.CONTINUOUS -> listOf(RunSegment(SegmentKind.RUN, (s.continuousRunMin ?: GOAL_RUN_MIN) * 60))
            RunMode.INTERVALS -> (1..s.repeats).flatMap { i ->
                listOfNotNull(RunSegment(SegmentKind.RUN, s.runSec), RunSegment(SegmentKind.WALK, s.walkSec).takeIf { i < s.repeats })
            }
        }
        return RunSessionPlan(
            step = s.number,
            totalSteps = steps.size,
            mode = mode,
            title = title(s, mode),
            segments = listOf(warm) + body + cool,
            targetDistanceM = s.targetDistanceM,
        )
    }

    /** Np. „Bieg 20 min ciągiem” albo „5 × 3 min biegu / 1:30 marszu”. */
    fun title(s: RunStep, mode: RunMode): String = when {
        s.targetDistanceM != null && mode == RunMode.CONTINUOUS -> "Bieg 5 km ciągiem"
        mode == RunMode.CONTINUOUS -> "Bieg ${s.continuousRunMin} min ciągiem"
        s.targetDistanceM != null -> "5 km: ${s.repeats} × ${clock(s.runSec)} biegu / ${clock(s.walkSec)} marszu"
        else -> "${s.repeats} × ${clock(s.runSec)} biegu / ${clock(s.walkSec)} marszu"
    }

    /** Opis kroków do planu dnia na telefonie. */
    fun describe(plan: RunSessionPlan, place: RunPlace): List<String> = buildList {
        add("5 min szybkiego marszu na rozgrzewkę.")
        when (plan.mode) {
            RunMode.CONTINUOUS -> {
                val run = plan.segments.first { it.isRun }
                if (plan.targetDistanceM != null) add("Bieg bardzo wolno, aż zegarek pokaże 5 km.")
                else add("${run.durationSec / 60} min bardzo wolnego biegu: tempo, przy którym mówisz pełnymi zdaniami.")
                add("Zegarek każe przejść w marsz, gdy tętno za długo jest za wysokie, i zawoła z powrotem do biegu.")
            }
            RunMode.INTERVALS -> add("${plan.title}. Zegarek wibruje i mówi przy każdej zmianie.")
        }
        add("5 min marszu na koniec, potem łydki i biodra (bez wyginania pleców).")
        if (place == RunPlace.TREADMILL) add("Na bieżni nachylenie 1%, prędkość tak, żeby dało się rozmawiać.")
    }

    /** Krok docelowy w trybie ciągłym trwa do 5 km; zapas czasu na wypadek bardzo wolnego tempa. */
    private const val GOAL_RUN_MIN = 45

    fun clock(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return if (s == 0) "$m min" else String.format(Locale.ROOT, "%d:%02d", m, s)
    }
}
