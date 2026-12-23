package com.zacco.rytm.domain.profile

import com.zacco.rytm.domain.exercise.Muscle
import com.zacco.rytm.domain.planner.Equipment
import com.zacco.rytm.domain.planner.MobilityPrefs
import com.zacco.rytm.domain.planner.PlannerConfig
import java.time.LocalTime
import kotlin.math.roundToInt

/** Ustawienia silnika wyliczone z [PersonalProfile]. Wartości domyślne (z sekcji 13) służą testom. */
data class UserProfile(
    val weightKg: Double = 80.0,
    val heightCm: Int = 187,
    val nutrition: NutritionTargets = NutritionTargets(),
    val sleep: SleepTarget = SleepTarget(),
    /** Tętno maksymalne do szacowania RPE z tętna, gdy brak oceny po treningu. Bez wieku i testu: 190. */
    val maxHr: Int = 190,
    /** Jaką część kcal z treningu (z zegarka) doliczać do celu dnia. Tak samo jak w Fitatu: 0,75. */
    val trainingKcalFactor: Double = 0.75,
    val planner: PlannerConfig = PlannerConfig(),
    val equipment: Equipment = Equipment(),
    val goal: Goal = Goal.RECOMP,
    val goalNote: String = "",
    val name: String = "",
    /** Partie, na których osoba chce się skupić; sesje siłowe dostają na nie dodatkowe ćwiczenie. */
    val focus: Set<Muscle> = emptySet(),
    val mobility: MobilityPrefs = MobilityPrefs(),
    /** „Dbam o lędźwie”: zestawy po meczu i wzmocnienie w planie ([com.zacco.rytm.domain.coach.BackCare]). */
    val backCare: Boolean = false,
    /** Korekta celu kcal z pętli jedzenie–waga (już zawarta w [nutrition]). */
    val kcalAdjust: Int = 0,
    /** Ostatni przegląd celu kcal; null: jeszcze nie ma od czego liczyć. */
    val kcalReviewedOn: java.time.LocalDate? = null,
    val goals: List<com.zacco.rytm.domain.goals.UserGoal> = emptyList(),
)

/** Cele z Fitatu pod rekompozycję. */
data class NutritionTargets(
    val kcal: Int = 2300,
    val proteinG: Int = 161,
    val fatG: Int = 72,
    val carbsG: Int = 253,
    /** Docelowe tempo zmiany wagi (kg/tydzień); lekki deficyt przy rekompozycji. */
    val weeklyWeightChangeKg: Double = -0.25,
) {
    fun proteinPerKg(weightKg: Double): Double = proteinG / weightKg

    /** Korekta z pętli jedzenie–waga: kcal zmieniamy węglowodanami, białko zostaje. */
    fun adjusted(deltaKcal: Int): NutritionTargets =
        if (deltaKcal == 0) this else copy(kcal = kcal + deltaKcal, carbsG = (carbsG + deltaKcal / 4).coerceAtLeast(50))

    /**
     * Cel dnia z doliczonym treningiem. Białko i tłuszcz rosną proporcjonalnie do kcal (jak w Fitatu), ale najwyżej
     * o [TRAINING_PROTEIN_FAT_MAX] (15%); reszta dodatkowych kcal idzie w węglowodany. Przy zwykłym treningu wychodzi
     * prawie to samo co w Fitatu, a po długim wysiłku (np. 20 km) nadwyżka trafia głównie w węgle, czyli paliwo.
     */
    fun withTraining(extraKcal: Int): NutritionTargets {
        if (extraKcal <= 0 || kcal <= 0) return this
        val f = ((kcal + extraKcal).toDouble() / kcal).coerceAtMost(1 + TRAINING_PROTEIN_FAT_MAX)
        val protein = (proteinG * f).roundToInt()
        val fat = (fatG * f).roundToInt()
        val baseCarbsKcal = kcal - proteinG * 4 - fatG * 9
        val carbsKcal = baseCarbsKcal + extraKcal - (protein - proteinG) * 4 - (fat - fatG) * 9
        val carbs = if (baseCarbsKcal > 0) (carbsG * carbsKcal.toDouble() / baseCarbsKcal).roundToInt() else carbsG + carbsKcal / 4
        return copy(kcal = kcal + extraKcal, proteinG = protein, fatG = fat, carbsG = carbs.coerceAtLeast(carbsG))
    }

    companion object {
        /** O ile najwyżej rosną białko i tłuszcz w dniu treningu. */
        const val TRAINING_PROTEIN_FAT_MAX = 0.15
    }
}

data class SleepTarget(
    val onsetFrom: LocalTime = LocalTime.MIDNIGHT,
    val onsetTo: LocalTime = LocalTime.of(1, 0),
    val minDurationMin: Int = 7 * 60,
    val maxDurationMin: Int = 8 * 60,
)
