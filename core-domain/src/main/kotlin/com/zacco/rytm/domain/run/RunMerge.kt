package com.zacco.rytm.domain.run

import com.zacco.rytm.domain.model.Activity
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Bieg prowadzony przez Rytm, a nagrany równolegle w Samsung Health. Zegarek oddaje wtedy czujniki
 * aplikacji Samsunga, więc Rytm ma plan, odcinki, RPE i ból, a Samsung dystans, GPS i tętno.
 * Łączymy oba: struktura z Rytmu, pomiary z nagrania Samsunga.
 */
object RunMerge {

    /** Długość kubełka w serii tętna z Health Connect. */
    const val SERIES_STEP_SEC = 30

    const val SAMSUNG = "com.sec.android.app.shealth"

    fun sourceName(origin: String?): String = when (origin) {
        SAMSUNG -> "Samsung Health"
        "com.google.android.apps.fitness" -> "Fit"
        null -> "innej aplikacji"
        else -> origin.substringAfterLast('.')
    }

    /**
     * Uzupełnia bieg z Rytmu pomiarami z aktywności, którą deduplikacja oznaczyła jako lepiej zmierzoną
     * ([Activity.measuredBy]). Bez takiej aktywności zwraca bieg bez zmian.
     */
    fun apply(log: RunLog, activity: Activity?, zones: RunZones?): RunLog {
        val by = activity?.measuredBy ?: return log
        if (log.external) return log
        val distance = activity.distanceM ?: return log
        val z = zones ?: log.zones
        val totalSec = ((activity.measuredMin ?: activity.durationMin) * 60).coerceAtLeast(60)
        // Tempo z całego nagrania Samsunga; dystans odcinków biegu Rytmu proporcjonalnie do ich czasu.
        val runTime = log.runSec + log.walkBreakSec
        val runDistance = if (runTime > 0) (distance * runTime / totalSec).coerceAtMost(distance) else distance
        val series = activity.hrSeries.filter { it in 30..240 }
        val runAvg = series.takeIf { it.isNotEmpty() }?.average()?.roundToInt() ?: activity.avgHr
        val highShare = when {
            z == null -> null
            series.isNotEmpty() -> series.count { it > z.easyTop }.toDouble() / series.size
            runAvg != null -> estimateHighShare(runAvg, z)
            else -> null
        }
        val zoneSec = if (z != null && series.isNotEmpty()) {
            (1..5).map { zone -> series.count { z.zone(it) == zone } * SERIES_STEP_SEC }
        } else {
            log.zoneSec
        }
        return log.copy(
            distanceM = distance,
            runDistanceM = runDistance,
            bodyDistanceM = distance,
            avgHr = activity.avgHr ?: runAvg ?: log.avgHr,
            runAvgHr = runAvg ?: log.runAvgHr,
            maxHr = series.maxOrNull() ?: log.maxHr,
            hrHighSec = highShare?.let { (it * log.runSec).roundToInt() } ?: log.hrHighSec,
            zoneSec = zoneSec,
            kcal = activity.kcal ?: log.kcal,
            hrCoverage = if (runAvg != null) 1.0 else log.hrCoverage,
            measuredBy = sourceName(by),
        )
    }

    /** Bez serii tętna: udział czasu ponad granicą „spokojnie” szacowany ze średniej. */
    fun estimateHighShare(avg: Int, zones: RunZones): Double {
        val lo = zones.easyTop - 10
        val hi = zones.walkAt
        return when {
            avg <= lo -> 0.0
            avg >= hi -> 1.0
            else -> (avg - lo).toDouble() / (hi - lo)
        }
    }

    /**
     * Seria tętna co [SERIES_STEP_SEC] s ze zgrubnych próbek Health Connect. Pusty kubełek dostaje
     * poprzednią wartość (krótkie dziury w odczycie); początek bez próbek pomijamy.
     */
    fun series(samples: List<Pair<Instant, Int>>, start: Instant, end: Instant): List<Int> {
        val totalSec = (end.epochSecond - start.epochSecond).coerceAtLeast(0)
        val buckets = ((totalSec + SERIES_STEP_SEC - 1) / SERIES_STEP_SEC).toInt()
        if (samples.isEmpty() || buckets <= 0) return emptyList()
        val sums = LongArray(buckets)
        val counts = IntArray(buckets)
        for ((t, bpm) in samples) {
            if (t < start || t >= end || bpm !in 30..240) continue
            val i = ((t.epochSecond - start.epochSecond) / SERIES_STEP_SEC).toInt().coerceIn(0, buckets - 1)
            sums[i] += bpm.toLong()
            counts[i]++
        }
        val out = mutableListOf<Int>()
        var last: Int? = null
        for (i in 0 until buckets) {
            val v = if (counts[i] > 0) (sums[i] / counts[i]).toInt() else last
            if (v != null) out += v
            last = v
        }
        return out
    }
}
