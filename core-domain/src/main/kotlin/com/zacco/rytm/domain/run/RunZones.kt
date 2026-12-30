package com.zacco.rytm.domain.run

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * Progi tętna biegu z rezerwy tętna (Karvonen): spoczynkowe + procent × (maks. − spoczynkowe).
 * U początkującego tętno w biegu rośnie szybko, więc granica „zwolnij” jest na górze strefy 3,
 * a marsz dopiero przy dłuższym przekroczeniu strefy 4. Te same progi przy biegu z kimś.
 */
@Serializable
data class RunZones(
    val maxHr: Int,
    val restingHr: Int,
    /** Powyżej: „zwolnij”. */
    val easyTop: Int,
    /** Powyżej przez [RunCoach.WALK_TRIGGER_SEC]: marsz (tryb ciągły). */
    val walkAt: Int,
    /** Poniżej: wracamy do biegu po marszu. */
    val resumeAt: Int,
) {
    /** Strefa 1–5 z procentu rezerwy tętna. */
    fun zone(hr: Int): Int {
        val pct = reservePct(hr)
        return when {
            pct < 0.60 -> 1
            pct < 0.70 -> 2
            pct < 0.80 -> 3
            pct < 0.90 -> 4
            else -> 5
        }
    }

    fun reservePct(hr: Int): Double = (hr - restingHr).toDouble() / (maxHr - restingHr).coerceAtLeast(1)

    companion object {
        const val EASY_TOP = 0.75
        const val WALK_AT = 0.82
        const val RESUME_AT = 0.68

        /** [restingHr] null (brak danych): 62, typowo dla aktywnego dorosłego. */
        fun of(maxHr: Int, restingHr: Int?): RunZones {
            val rest = (restingHr ?: 62).coerceIn(35, 100)
            val max = maxHr.coerceIn(rest + 40, 230)
            fun at(p: Double) = (rest + p * (max - rest)).roundToInt()
            return RunZones(max, rest, at(EASY_TOP), at(WALK_AT), at(RESUME_AT))
        }
    }
}
