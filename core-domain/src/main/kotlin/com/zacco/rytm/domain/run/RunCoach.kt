package com.zacco.rytm.domain.run

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** Ustawienia wybrane przed startem. */
@Serializable
data class RunSettings(
    val mode: RunMode = RunMode.CONTINUOUS,
    val place: RunPlace = RunPlace.OUTDOOR,
    /** Bieg z kimś (rozmowa): rzadziej głos, więcej wibracji, łagodniejsza ocena tempa. Progi tętna bez zmian. */
    val withPartner: Boolean = false,
    val voice: Boolean = true,
    /** Czas ruchu staje przy zatrzymaniu (światła, pies); czas całkowity i tętno lecą dalej. */
    val autoPause: Boolean = true,
)

/** Jak zegarek ma zasygnalizować komunikat. */
@Serializable
enum class Vibe { RUN, WALK, WARN, TICK, DONE }

@Serializable
enum class CueType { SEGMENT, PRE_CHANGE, WALK_NOW, RUN_AGAIN, SLOW_DOWN, TOO_FAST, WARMUP_EASY, SPLIT, HALF, LAST_MINUTE, FINISH }

/** Komunikat dla biegacza: napis na ekranie, wibracja i (gdy [speak]) głos. */
@Serializable
data class Cue(val type: CueType, val text: String, val vibe: Vibe, val speak: Boolean)

/** Statystyka jednego odcinka planu (do podsumowania i wykresu). */
@Serializable
data class SegmentStat(
    val kind: SegmentKind,
    val plannedSec: Int,
    val ms: Long = 0,
    val walkBreakMs: Long = 0,
    val distanceM: Double = 0.0,
    val hrSum: Long = 0,
    val hrCount: Int = 0,
) {
    val avgHr: Int? get() = if (hrCount > 0) (hrSum / hrCount).toInt() else null
    val sec: Int get() = (ms / 1000).toInt()
    val walkBreakSec: Int get() = (walkBreakMs / 1000).toInt()
}

/**
 * Stan biegu na zegarku. Zapisywany po każdej sekundzie (system potrafi zabić proces), więc same proste typy.
 * Czas odcinków liczy się czasem ruchu: przy autopauzie odcinek stoi.
 */
@Serializable
data class RunState(
    val id: String,
    val startedAtMs: Long,
    val plan: RunSessionPlan,
    val settings: RunSettings,
    val zones: RunZones,
    /** Spokojne tempo z poprzednich biegów (s/km); null: jeszcze nie wiemy, więc bez uwag o tempie. */
    val easyPaceSecPerKm: Int? = null,
    val segIdx: Int = 0,
    val segElapsedMs: Long = 0,
    val walkBreak: Boolean = false,
    val manualWalk: Boolean = false,
    val walkBreakElapsedMs: Long = 0,
    val walkBreaks: Int = 0,
    val hrAboveWalkSinceMs: Long? = null,
    val hrAboveEasySinceMs: Long? = null,
    val hrBelowResumeSinceMs: Long? = null,
    val fastSinceMs: Long? = null,
    val lastCueAtMs: Map<CueType, Long> = emptyMap(),
    val paused: Boolean = false,
    val autoPaused: Boolean = false,
    val lastTickMs: Long = startedAtMs,
    val lastDistanceM: Double? = null,
    val distanceM: Double = 0.0,
    /** Dystans po rozgrzewce (bieg i marsz programu), do celu 5 km. */
    val bodyDistanceM: Double = 0.0,
    val movingMs: Long = 0,
    val runMs: Long = 0,
    val walkMs: Long = 0,
    val hrHighMs: Long = 0,
    val zoneMs: List<Long> = List(5) { 0L },
    val hrSum: Long = 0,
    val hrCount: Int = 0,
    val maxHr: Int? = null,
    val lastHr: Int? = null,
    val lastPaceSecPerKm: Double? = null,
    val splitsSec: List<Int> = emptyList(),
    val lastSplitMovingMs: Long = 0,
    val segments: List<SegmentStat> = plan.segments.map { SegmentStat(it.kind, it.durationSec) },
    val flags: Set<String> = emptySet(),
    val finished: Boolean = false,
    val endedAtMs: Long? = null,
    val lastCue: Cue? = null,
    val lastCueMs: Long? = null,
) {
    val segment: RunSegment? get() = plan.segments.getOrNull(segIdx)

    /** Faza widoczna na ekranie: w odcinku biegu z przerwą na marsz to „marsz”. */
    val phase: SegmentKind? get() = segment?.kind?.let { if (it == SegmentKind.RUN && walkBreak) SegmentKind.WALK else it }

    val avgHr: Int? get() = if (hrCount > 0) (hrSum / hrCount).toInt() else null

    fun segmentLeftSec(): Int? {
        val s = segment ?: return null
        if (isDistanceSegment()) return null
        return ((s.durationSec * 1000L - segElapsedMs + 999) / 1000).toInt().coerceAtLeast(0)
    }

    /** Ostatni odcinek biegu w kroku docelowym (tryb ciągły) trwa do 5 km, a nie na czas. */
    fun isDistanceSegment(): Boolean =
        plan.targetDistanceM != null && plan.mode == RunMode.CONTINUOUS && segment?.isRun == true

    fun distanceLeftM(): Int? = plan.targetDistanceM?.takeIf { isDistanceSegment() }?.let { (it - bodyDistanceM).roundToInt().coerceAtLeast(0) }

    val runSegmentsTotal: Int get() = plan.segments.count { it.isRun }

    /** Który to odcinek biegu (od 1); 0 przed pierwszym. */
    val runSegmentNo: Int get() = plan.segments.take(segIdx + 1).count { it.isRun }
}

/**
 * Trener na żywo: dostaje co sekundę tętno, dystans i tempo, prowadzi odcinki i mówi, co zmienić.
 * Czysta logika, czas zawsze z zewnątrz, więc da się ją przetestować bez zegarka.
 */
object RunCoach {

    const val WALK_TRIGGER_SEC = 25
    const val SLOW_TRIGGER_SEC = 15
    const val RESUME_HOLD_SEC = 10
    const val WALK_MIN_SEC = 45
    const val WALK_MAX_SEC = 150
    const val PRE_CHANGE_SEC = 5
    const val FAST_TRIGGER_SEC = 30
    const val FAST_EARLY_SEC = 5 * 60
    private const val MAX_TICK_MS = 30_000L

    fun start(
        id: String,
        plan: RunSessionPlan,
        settings: RunSettings,
        zones: RunZones,
        easyPaceSecPerKm: Int?,
        nowMs: Long,
    ): Pair<RunState, List<Cue>> {
        val s = RunState(id, nowMs, plan, settings, zones, easyPaceSecPerKm)
        val first = segmentCue(s, 0) ?: return s to emptyList()
        return s.copy(lastCue = first, lastCueMs = nowMs) to listOf(first)
    }

    /**
     * Jedna sekunda biegu. [moving] z autopauzy Health Services (albo zawsze true, gdy wyłączona).
     * [distanceM] to dystans całkowity od startu.
     */
    fun tick(state: RunState, nowMs: Long, hr: Int?, distanceM: Double?, paceSecPerKm: Double?, moving: Boolean = true): Pair<RunState, List<Cue>> {
        if (state.finished) return state to emptyList()
        val cues = mutableListOf<Cue>()
        val dt = (nowMs - state.lastTickMs).coerceIn(0, MAX_TICK_MS)
        val validHr = hr?.takeIf { it in 30..240 }
        val autoPaused = state.settings.autoPause && !moving
        val active = !state.paused && !autoPaused
        var s = state.copy(lastTickMs = nowMs, autoPaused = autoPaused, lastHr = validHr ?: state.lastHr, lastPaceSecPerKm = paceSecPerKm)

        // Dystans: przyrost przypisany do bieżącego odcinka.
        val dDist = if (distanceM != null && state.lastDistanceM != null) (distanceM - state.lastDistanceM).coerceAtLeast(0.0) else 0.0
        // Dystans sumujemy przyrostami: po restarcie treningu w Health Services licznik zaczyna od zera.
        if (distanceM != null) s = s.copy(lastDistanceM = distanceM, distanceM = s.distanceM + dDist)
        val seg = s.segment ?: return finish(s, nowMs, cues) to cues
        val inBody = seg.kind == SegmentKind.RUN || seg.kind == SegmentKind.WALK
        if (inBody) s = s.copy(bodyDistanceM = s.bodyDistanceM + dDist)

        // Tętno: średnia, maksimum i czas w strefach liczą się przez cały trening.
        if (validHr != null) {
            val z = s.zones.zone(validHr) - 1
            s = s.copy(
                hrSum = s.hrSum + validHr,
                hrCount = s.hrCount + 1,
                maxHr = maxOf(s.maxHr ?: 0, validHr),
                zoneMs = s.zoneMs.mapIndexed { i, v -> if (i == z) v + dt else v },
            )
        }

        if (active) {
            val running = seg.kind == SegmentKind.RUN && !s.walkBreak
            s = s.copy(
                movingMs = s.movingMs + dt,
                segElapsedMs = s.segElapsedMs + dt,
                runMs = s.runMs + if (running) dt else 0,
                walkMs = s.walkMs + if (!running) dt else 0,
                walkBreakElapsedMs = if (s.walkBreak) s.walkBreakElapsedMs + dt else 0,
                hrHighMs = s.hrHighMs + if (running && validHr != null && validHr > s.zones.easyTop) dt else 0,
                segments = s.segments.mapIndexed { i, st ->
                    if (i != s.segIdx) st else st.copy(
                        ms = st.ms + dt,
                        walkBreakMs = st.walkBreakMs + if (s.walkBreak) dt else 0,
                        distanceM = st.distanceM + dDist,
                        hrSum = st.hrSum + (validHr ?: 0),
                        hrCount = st.hrCount + if (validHr != null) 1 else 0,
                    )
                },
            )
            s = splits(s, cues)
            s = guide(s, nowMs, validHr, paceSecPerKm, cues)
            s = advance(s, nowMs, cues)
        }
        cues.lastOrNull()?.let { s = s.copy(lastCue = it, lastCueMs = nowMs) }
        return s to cues
    }

    /** Przycisk „Marsz”: przerwa na żądanie (np. pod górę, kolka). */
    fun walkNow(state: RunState, nowMs: Long): RunState =
        if (state.segment?.isRun == true && !state.walkBreak) {
            state.copy(walkBreak = true, manualWalk = true, walkBreakElapsedMs = 0, walkBreaks = state.walkBreaks + 1, hrBelowResumeSinceMs = null)
        } else {
            state
        }

    /** Przycisk „Biegnę”: koniec przerwy. */
    fun runNow(state: RunState): RunState =
        if (state.walkBreak) state.copy(walkBreak = false, manualWalk = false, walkBreakElapsedMs = 0, hrAboveWalkSinceMs = null, hrAboveEasySinceMs = null) else state

    fun pause(state: RunState, paused: Boolean): RunState = state.copy(paused = paused)

    /** Pomija bieżący odcinek (np. rozgrzewka zrobiona w drodze). */
    fun skip(state: RunState, nowMs: Long): Pair<RunState, List<Cue>> {
        val cues = mutableListOf<Cue>()
        val s = next(state.copy(walkBreak = false, manualWalk = false), nowMs, cues)
        return (cues.lastOrNull()?.let { s.copy(lastCue = it, lastCueMs = nowMs) } ?: s) to cues
    }

    /** Zakończenie przed czasem albo po schłodzeniu. */
    fun end(state: RunState, nowMs: Long): RunState = if (state.finished) state else state.copy(finished = true, endedAtMs = nowMs)

    // --- prowadzenie ---

    private fun guide(state: RunState, nowMs: Long, hr: Int?, pace: Double?, cues: MutableList<Cue>): RunState {
        var s = state
        val seg = s.segment ?: return s
        val z = s.zones
        val partner = s.settings.withPartner
        when (seg.kind) {
            SegmentKind.RUN -> {
                if (s.walkBreak) {
                    val below = hr != null && hr <= z.resumeAt
                    s = s.copy(hrBelowResumeSinceMs = if (below) s.hrBelowResumeSinceMs ?: nowMs else null)
                    val held = s.hrBelowResumeSinceMs?.let { nowMs - it >= RESUME_HOLD_SEC * 1000L } == true
                    val elapsed = s.walkBreakElapsedMs / 1000
                    val minSec = if (s.manualWalk) 60 else WALK_MIN_SEC
                    // Bez tętna (zły odczyt) wracamy po minimalnym czasie; zawsze najpóźniej po WALK_MAX_SEC.
                    val ready = elapsed >= minSec && (held || hr == null && s.lastHr == null) || elapsed >= WALK_MAX_SEC
                    if (ready && s.segmentLeftSec()?.let { it > 20 } != false) {
                        s = runNow(s)
                        cues += Cue(CueType.RUN_AGAIN, "Wracamy do biegu. Bardzo spokojnie.", Vibe.RUN, speak = true)
                    }
                    return s
                }
                // Za wysokie tętno: najpierw „zwolnij”, przy dłuższym przekroczeniu marsz.
                val aboveWalk = hr != null && hr >= z.walkAt
                val aboveEasy = hr != null && hr > z.easyTop
                s = s.copy(
                    hrAboveWalkSinceMs = if (aboveWalk) s.hrAboveWalkSinceMs ?: nowMs else null,
                    hrAboveEasySinceMs = if (aboveEasy) s.hrAboveEasySinceMs ?: nowMs else null,
                )
                if (aboveWalk && nowMs - s.hrAboveWalkSinceMs!! >= WALK_TRIGGER_SEC * 1000L && (s.segmentLeftSec() ?: Int.MAX_VALUE) > 30) {
                    s = s.copy(walkBreak = true, manualWalk = false, walkBreakElapsedMs = 0, walkBreaks = s.walkBreaks + 1, hrBelowResumeSinceMs = null, hrAboveWalkSinceMs = null)
                    cues += Cue(CueType.WALK_NOW, "Przejdź w marsz. Tętno $hr, wrócimy, jak spadnie.", Vibe.WALK, speak = true)
                    return s
                }
                if (aboveEasy && nowMs - s.hrAboveEasySinceMs!! >= SLOW_TRIGGER_SEC * 1000L && ready(s, CueType.SLOW_DOWN, nowMs, if (partner) 120 else 60)) {
                    s = s.cue(CueType.SLOW_DOWN, nowMs)
                    cues += Cue(CueType.SLOW_DOWN, "Zwolnij. Tętno $hr, granica ${z.easyTop}.", Vibe.WARN, speak = !partner)
                    return s
                }
                // Tempo: początkujący zaczynają za szybko. Na bieżni zegarek źle mierzy tempo, więc bez uwag.
                val easy = s.easyPaceSecPerKm
                if (easy != null && pace != null && pace > 0 && s.settings.place == RunPlace.OUTDOOR && s.segElapsedMs >= 60_000) {
                    val tolerance = if (partner) 0.15 else 0.08
                    val early = s.segElapsedMs < FAST_EARLY_SEC * 1000L
                    val fast = pace < easy * (1 - tolerance) && (early || hr != null && hr >= z.resumeAt)
                    s = s.copy(fastSinceMs = if (fast) s.fastSinceMs ?: nowMs else null)
                    if (fast && nowMs - s.fastSinceMs!! >= FAST_TRIGGER_SEC * 1000L && ready(s, CueType.TOO_FAST, nowMs, if (partner) 180 else 90)) {
                        s = s.cue(CueType.TOO_FAST, nowMs)
                        cues += Cue(CueType.TOO_FAST, "Za szybko: ${paceText(pace.roundToInt())}, spokojne to ${paceText(easy)}.", Vibe.WARN, speak = !partner)
                    }
                }
            }
            SegmentKind.WARMUP -> {
                val aboveEasy = hr != null && hr > z.easyTop
                s = s.copy(hrAboveEasySinceMs = if (aboveEasy) s.hrAboveEasySinceMs ?: nowMs else null)
                if (aboveEasy && nowMs - s.hrAboveEasySinceMs!! >= 30_000 && "warmup-easy" !in s.flags) {
                    s = s.copy(flags = s.flags + "warmup-easy")
                    cues += Cue(CueType.WARMUP_EASY, "Wolniej, to dopiero rozgrzewka.", Vibe.WARN, speak = !partner)
                }
            }
            else -> Unit
        }
        return s
    }

    private fun splits(state: RunState, cues: MutableList<Cue>): RunState {
        val km = (state.distanceM / 1000).toInt()
        if (km <= state.splitsSec.size) return state
        val sec = ((state.movingMs - state.lastSplitMovingMs) / 1000).toInt()
        val s = state.copy(splitsSec = state.splitsSec + sec, lastSplitMovingMs = state.movingMs)
        // Na bieżni dystans z zegarka jest przybliżony, więc bez ogłaszania tempa.
        if (state.settings.place == RunPlace.OUTDOOR) {
            val hr = state.lastHr?.let { ", tętno $it" }.orEmpty()
            cues += Cue(CueType.SPLIT, "Kilometr $km. Tempo ${paceText(sec)}$hr.", Vibe.TICK, speak = !state.settings.withPartner)
        }
        return s
    }

    private fun advance(state: RunState, nowMs: Long, cues: MutableList<Cue>): RunState {
        var s = state
        val seg = s.segment ?: return s
        if (s.isDistanceSegment()) {
            val target = s.plan.targetDistanceM!!
            val left = target - s.bodyDistanceM
            if (left <= 500 && "last-500" !in s.flags) {
                s = s.copy(flags = s.flags + "last-500")
                cues += Cue(CueType.LAST_MINUTE, "Jeszcze 500 metrów do 5 kilometrów.", Vibe.TICK, speak = true)
            }
            val timeUp = s.segElapsedMs >= seg.durationSec * 1000L
            return if (left <= 0 || timeUp) next(s, nowMs, cues) else s
        }
        val left = seg.durationSec * 1000L - s.segElapsedMs
        if (left <= 0) return next(s, nowMs, cues)
        val key = "pre-${s.segIdx}"
        if (left <= PRE_CHANGE_SEC * 1000L && key !in s.flags && s.segIdx + 1 < s.plan.segments.size) {
            s = s.copy(flags = s.flags + key)
            cues += Cue(CueType.PRE_CHANGE, "Za 5 sekund zmiana.", Vibe.TICK, speak = false)
        }
        if (seg.isRun && s.runSegmentNo == s.runSegmentsTotal && seg.durationSec >= 180 && left <= 60_000 && "last-minute" !in s.flags) {
            s = s.copy(flags = s.flags + "last-minute")
            cues += Cue(CueType.LAST_MINUTE, "Ostatnia minuta biegu.", Vibe.TICK, speak = !s.settings.withPartner)
        }
        val plannedRunMs = s.plan.runSec * 1000L
        if (seg.isRun && plannedRunMs >= 10 * 60_000 && s.runMs + s.segmentsWalkBreakMs() >= plannedRunMs / 2 && "half" !in s.flags) {
            s = s.copy(flags = s.flags + "half")
            if (!s.settings.withPartner) cues += Cue(CueType.HALF, "Połowa biegu za Tobą.", Vibe.TICK, speak = true)
        }
        return s
    }

    private fun RunState.segmentsWalkBreakMs(): Long = segments.filter { it.kind == SegmentKind.RUN }.sumOf { it.walkBreakMs }

    private fun next(state: RunState, nowMs: Long, cues: MutableList<Cue>): RunState {
        val idx = state.segIdx + 1
        val s = state.copy(
            segIdx = idx,
            segElapsedMs = 0,
            walkBreak = false,
            manualWalk = false,
            walkBreakElapsedMs = 0,
            hrAboveWalkSinceMs = null,
            hrAboveEasySinceMs = null,
            hrBelowResumeSinceMs = null,
            fastSinceMs = null,
        )
        if (idx >= s.plan.segments.size) return finish(s, nowMs, cues)
        segmentCue(s, idx)?.let { cues += it }
        return s
    }

    private fun finish(state: RunState, nowMs: Long, cues: MutableList<Cue>): RunState {
        if (state.finished) return state
        cues += Cue(CueType.FINISH, "Koniec treningu. Dobra robota! Oceń, jak było.", Vibe.DONE, speak = true)
        return state.copy(finished = true, endedAtMs = nowMs, lastCue = cues.last(), lastCueMs = nowMs)
    }

    private fun segmentCue(s: RunState, idx: Int): Cue? {
        val seg = s.plan.segments.getOrNull(idx) ?: return null
        val len = RunProgram.clock(seg.durationSec)
        return when (seg.kind) {
            SegmentKind.WARMUP -> Cue(CueType.SEGMENT, "Rozgrzewka: $len szybkiego marszu.", Vibe.WALK, speak = true)
            SegmentKind.RUN -> {
                val runNo = s.plan.segments.take(idx + 1).count { it.isRun }
                val total = s.plan.segments.count { it.isRun }
                val what = when {
                    s.plan.targetDistanceM != null && s.plan.mode == RunMode.CONTINUOUS -> "Bieg do 5 kilometrów, bardzo spokojnie."
                    total > 1 -> "Bieg $runNo z $total: $len."
                    else -> "Bieg: $len, tempo rozmowy."
                }
                Cue(CueType.SEGMENT, what, Vibe.RUN, speak = true)
            }
            SegmentKind.WALK -> Cue(CueType.SEGMENT, "Marsz: $len.", Vibe.WALK, speak = true)
            SegmentKind.COOLDOWN -> Cue(CueType.SEGMENT, "Koniec biegu. $len marszu na schłodzenie.", Vibe.DONE, speak = true)
        }
    }

    private fun ready(s: RunState, type: CueType, nowMs: Long, cooldownSec: Int): Boolean =
        s.lastCueAtMs[type]?.let { nowMs - it >= cooldownSec * 1000L } ?: true

    private fun RunState.cue(type: CueType, nowMs: Long) = copy(lastCueAtMs = lastCueAtMs + (type to nowMs))

    /** 6:45 /km; czytane głosem jako „6:45”. */
    fun paceText(secPerKm: Int): String = "%d:%02d".format(secPerKm / 60, secPerKm % 60)
}
