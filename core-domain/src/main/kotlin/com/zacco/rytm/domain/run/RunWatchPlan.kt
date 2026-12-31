package com.zacco.rytm.domain.run

import kotlinx.serialization.Serializable

/**
 * Co zegarek dostaje o biegu: obie wersje kroku, progi tętna i spokojne tempo.
 * Idzie jako JSON w polu stanu dnia, bo moduł synchronizacji nie zna modelu biegu.
 */
@Serializable
data class RunWatchPlan(
    val step: Int,
    val totalSteps: Int,
    val suggestedMode: RunMode,
    val continuous: RunSessionPlan,
    val intervals: RunSessionPlan,
    val zones: RunZones,
    val easyPaceSecPerKm: Int? = null,
    val treadmill: Boolean = false,
    /** Najważniejszy powód wyboru (np. „Wczoraj mecz: dziś z marszem”). */
    val why: String? = null,
    /** Wczoraj bieg: zegarek pokaże ostrzeżenie przed startem. */
    val ranYesterday: Boolean = false,
) {
    fun plan(mode: RunMode): RunSessionPlan = if (mode == RunMode.CONTINUOUS) continuous else intervals

    companion object {
        fun encode(p: RunWatchPlan): String = RunLog.json.encodeToString(serializer(), p)
        fun decode(s: String?): RunWatchPlan? = s?.let { runCatching { RunLog.json.decodeFromString(serializer(), it) }.getOrNull() }

        fun of(progress: RunProgress, zones: RunZones, treadmill: Boolean) = RunWatchPlan(
            step = progress.step,
            totalSteps = RunProgram.totalSteps,
            suggestedMode = progress.suggestedMode,
            continuous = progress.continuous,
            intervals = progress.intervals,
            zones = zones,
            easyPaceSecPerKm = progress.easyPaceSecPerKm,
            treadmill = treadmill,
            why = progress.reasons.firstOrNull { it.contains("lędźwie") || it.contains("ból", true) || it.contains("mecz") } ?: progress.reasons.firstOrNull(),
            ranYesterday = progress.ranYesterday,
        )
    }
}
