package com.zacco.rytm.domain.run

import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.time.RytmTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate

/**
 * Zapisany bieg programu: z zegarka (pełne dane odcinków) albo z Samsung Health przez Health Connect
 * (wtedy tylko czas, dystans i tętno, a krok liczy się jako zrobiony bez odcinków).
 */
@Serializable
data class RunLog(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val step: Int,
    val mode: RunMode,
    val place: RunPlace,
    val withPartner: Boolean = false,
    /** Ile biegu było w planie (s) i ile faktycznie (bez przerw na marsz). */
    val plannedRunSec: Int,
    val runSec: Int,
    /** Przerwy na marsz w odcinkach biegu (tryb ciągły). */
    val walkBreakSec: Int = 0,
    val walkBreaks: Int = 0,
    val movingSec: Int,
    val distanceM: Double? = null,
    /** Dystans w odcinkach biegu (bez rozgrzewki i marszu), do tempa i wydolności. */
    val runDistanceM: Double? = null,
    val targetDistanceM: Int? = null,
    val bodyDistanceM: Double? = null,
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    /** Średnie tętno w odcinkach biegu. */
    val runAvgHr: Int? = null,
    val zoneSec: List<Int> = emptyList(),
    /** Czas w biegu powyżej granicy „spokojnie”. */
    val hrHighSec: Int = 0,
    val splitsSec: List<Int> = emptyList(),
    val kcal: Int? = null,
    val segments: List<SegmentStat> = emptyList(),
    val zones: RunZones? = null,
    val rpe: Int? = null,
    /** Nazwy [BodyArea], które bolały po biegu. */
    val pain: List<String> = emptyList(),
    /** Bieg z Health Connect (Samsung Health) bez prowadzenia przez Rytm. */
    val external: Boolean = false,
    /** Jaka część czasu w odcinkach biegu miała tętno (0–1); null w starych zapisach. */
    val hrCoverage: Double? = null,
    /** Pomiary (dystans, tętno) uzupełnione z nagrania innej aplikacji, np. „Samsung Health”. */
    val measuredBy: String? = null,
) {
    val date: LocalDate get() = Instant.ofEpochMilli(startedAtMs).atZone(RytmTime.zone).toLocalDate()

    val painAreas: Set<BodyArea> get() = pain.mapNotNull { n -> BodyArea.entries.firstOrNull { it.name == n } }.toSet()

    val durationMin: Int get() = (((endedAtMs - startedAtMs) / 60_000).toInt()).coerceAtLeast(1)

    /** Ile planu zrobiono: czas w odcinkach biegu (z przerwami) do planu; przy celu 5 km dystans do celu. */
    val completion: Double
        get() {
            val target = targetDistanceM
            val body = bodyDistanceM
            if (target != null && body != null && mode == RunMode.CONTINUOUS) return (body / target).coerceIn(0.0, 1.0)
            if (plannedRunSec <= 0) return 1.0
            return ((runSec + walkBreakSec).toDouble() / plannedRunSec).coerceIn(0.0, 1.0)
        }

    /** Udział marszu w odcinkach biegu (0 = cały czas biegiem). */
    val walkShare: Double get() = if (runSec + walkBreakSec <= 0) 0.0 else walkBreakSec.toDouble() / (runSec + walkBreakSec)

    /** Średnie tempo biegu (s/km), tylko z odcinków biegu. */
    val runPaceSecPerKm: Int?
        get() {
            val d = runDistanceM ?: return null
            if (d < 300 || runSec < 120) return null
            return (runSec / (d / 1000.0)).toInt()
        }

    /**
     * Czy dane z zegarka są zbyt dziurawe, żeby je oceniać (np. inna aplikacja przejęła czujniki w trakcie).
     * Null, gdy wszystko w porządku.
     */
    val dataIssue: String?
        get() {
            if (external || measuredBy != null) return null
            val hrLost = hrCoverage != null && runSec >= 120 && hrCoverage < MIN_HR_COVERAGE
            val runTime = runSec + walkBreakSec
            val distLost = place == RunPlace.OUTDOOR && runTime >= 180 &&
                (runDistanceM ?: 0.0) / runTime < MIN_RUN_SPEED_MPS
            return when {
                hrLost && distLost -> "Zegarek zgubił tętno i dystans w trakcie biegu"
                hrLost -> "Zegarek zgubił tętno w trakcie biegu"
                distLost -> "Zegarek zgubił dystans w trakcie biegu"
                else -> null
            }
        }

    companion object {
        /** Poniżej tego udziału czasu z tętnem nie oceniamy tętna. */
        const val MIN_HR_COVERAGE = 0.6

        /** Wolniej niż ok. 17 min/km w odcinkach biegu to nie bieg, tylko utracony GPS i kroki. */
        const val MIN_RUN_SPEED_MPS = 1.0

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(r: RunLog): String = json.encodeToString(serializer(), r)
        fun decode(s: String): RunLog? = runCatching { json.decodeFromString(serializer(), s) }.getOrNull()

        /** Wynik z zegarka: stan trenera plus ocena po biegu. */
        fun of(s: RunState, rpe: Int?, pain: Set<BodyArea>, kcal: Int?): RunLog {
            val runSegs = s.segments.filter { it.kind == SegmentKind.RUN }
            val runHrCount = runSegs.sumOf { it.hrCount }
            val runSegSec = runSegs.sumOf { it.ms } / 1000.0
            // Dystans biegu bez przerw na marsz: proporcjonalnie do czasu, bo przerwa w marszu daje mało metrów.
            val runDist = runSegs.sumOf { st ->
                val run = (st.ms - st.walkBreakMs).coerceAtLeast(0).toDouble()
                val weighted = run + st.walkBreakMs * WALK_DISTANCE_SHARE
                if (weighted <= 0) 0.0 else st.distanceM * run / weighted
            }
            return RunLog(
                id = s.id,
                startedAtMs = s.startedAtMs,
                endedAtMs = s.endedAtMs ?: s.lastTickMs,
                step = s.plan.step,
                mode = s.plan.mode,
                place = s.settings.place,
                withPartner = s.settings.withPartner,
                plannedRunSec = s.plan.runSec,
                runSec = (s.runMs / 1000).toInt(),
                walkBreakSec = runSegs.sumOf { it.walkBreakSec },
                walkBreaks = s.walkBreaks,
                movingSec = (s.movingMs / 1000).toInt(),
                distanceM = s.distanceM.takeIf { it > 0 },
                runDistanceM = runDist.takeIf { it > 0 },
                targetDistanceM = s.plan.targetDistanceM,
                bodyDistanceM = s.bodyDistanceM.takeIf { it > 0 },
                avgHr = s.avgHr,
                maxHr = s.maxHr,
                runAvgHr = if (runHrCount > 0) (runSegs.sumOf { it.hrSum } / runHrCount).toInt() else null,
                zoneSec = s.zoneMs.map { (it / 1000).toInt() },
                hrHighSec = (s.hrHighMs / 1000).toInt(),
                splitsSec = s.splitsSec,
                kcal = kcal,
                segments = s.segments,
                zones = s.zones,
                rpe = rpe?.coerceIn(1, 10),
                pain = pain.map { it.name },
                hrCoverage = if (runSegSec >= 1) (runHrCount / runSegSec).coerceIn(0.0, 1.0) else null,
            )
        }

        /** Przerwa na marsz daje mniej więcej połowę metrów biegu w tym samym czasie. */
        private const val WALK_DISTANCE_SHARE = 0.5
    }
}
