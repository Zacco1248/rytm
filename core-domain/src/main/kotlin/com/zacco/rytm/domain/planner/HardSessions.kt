package com.zacco.rytm.domain.planner

import com.zacco.rytm.domain.load.HrProfile
import com.zacco.rytm.domain.load.LoadCalculator
import com.zacco.rytm.domain.model.Activity
import com.zacco.rytm.domain.model.ActivityType
import com.zacco.rytm.domain.time.RytmTime
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Wykonana sesja wytrzymałościowa dużo cięższa niż zwykle (np. 20 km biegu), po której plan przez [days] dni jest lżejszy.
 */
data class HardSession(
    val date: LocalDate,
    val minutes: Int,
    val load: Int,
    /** Typowe obciążenie jednej sesji tej osoby, punkt odniesienia. */
    val typicalLoad: Int,
    /** Ile kolejnych dni plan jest lżejszy (1–4). */
    val days: Int,
) {
    /** Dni po sesji z pełnym odciążeniem (spacer i mobilność zamiast treningu). */
    val restDays: Int get() = if (days >= 4) 2 else 1
}

/**
 * Regeneracja proporcjonalna do obciążenia. Sesja cardio porównywana jest z typową sesją z 28 dni (mediana sRPE,
 * co najmniej [MIN_TYPICAL]); im większa przewaga i im dłużej trwała, tym więcej dni lżej. Typowo u amatora:
 * 1–2 dni bez biegania (spacer, mobilność), do ok. 4. dnia bez interwałów i ciężkich nóg.
 */
object HardSessions {
    const val MIN_TYPICAL = 300
    private const val LOOKBACK_DAYS = 28L
    /** Sesje z tylu ostatnich dni mogą jeszcze wpływać na plan. */
    private const val WINDOW_DAYS = 5L

    /** Ile dni lżej po sesji o obciążeniu [load] i czasie [minutes]; 0: zwykła sesja. */
    fun daysFor(load: Int, minutes: Int, typical: Int): Int {
        val ratio = load.toDouble() / typical.coerceAtLeast(MIN_TYPICAL)
        var days = when {
            ratio >= 3.5 -> 4
            ratio >= 2.5 -> 3
            ratio >= 1.8 -> 2
            else -> 0
        }
        if (minutes >= 120) days = maxOf(days, 3) else if (minutes >= 90 && ratio >= 1.3) days = maxOf(days, 2)
        return days
    }

    /** Ciężkie sesje cardio z ostatnich dni przed [today] (i z [today]). */
    fun find(activities: List<Activity>, today: LocalDate, hr: HrProfile? = null): List<HardSession> {
        fun Activity.date() = start.atZone(RytmTime.zone).toLocalDate()
        fun Activity.loadOf() = LoadCalculator.effectiveLoad(this, hr) ?: (durationMin * DEFAULT_RPE)
        val counted = activities.filter { it.type !in SKIPPED && it.durationMin > 0 }
        return activities
            .filter { it.type == ActivityType.CARDIO && it.durationMin > 0 }
            .filter { it.date() in today.minusDays(WINDOW_DAYS)..today }
            .mapNotNull { a ->
                val before = counted.filter { it.id != a.id && it.date() in a.date().minusDays(LOOKBACK_DAYS)..a.date() }
                    .map { it.loadOf() }.sorted()
                val typical = (if (before.size >= 3) before[before.size / 2] else MIN_TYPICAL).coerceAtLeast(MIN_TYPICAL)
                val load = a.loadOf()
                val days = daysFor(load, a.durationMin, typical)
                if (days == 0) null else HardSession(a.date(), a.durationMin, load, typical, days)
            }
    }

    fun describe(s: HardSession): String {
        val ratio = (s.load.toDouble() / s.typicalLoad * 10).roundToInt() / 10.0
        val times = "%.1f".format(java.util.Locale.ROOT, ratio).replace('.', ',')
        return "${s.minutes} min, ok. $times× więcej niż zwykła sesja"
    }

    private const val DEFAULT_RPE = 5
    private val SKIPPED = setOf(ActivityType.WALK, ActivityType.MOBILITY)
}
