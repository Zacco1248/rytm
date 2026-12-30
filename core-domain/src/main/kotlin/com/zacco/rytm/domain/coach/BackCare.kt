package com.zacco.rytm.domain.coach

import com.zacco.rytm.domain.exercise.ExerciseGuide
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.model.DayKind
import com.zacco.rytm.domain.model.PlannedDay
import com.zacco.rytm.domain.model.PlannedExercise
import com.zacco.rytm.domain.model.StrengthWorkout

/**
 * Dbanie o odcinek lędźwiowy (opcja w profilu albo „lędźwie” w check-inie): krótkie rozluźnienie po meczu i dzień
 * po nim, wzmocnienie dokładane do sesji siłowych i mobilności, zamiany ćwiczeń z przeprostem albo zginaniem tułowia
 * i wskazówki do ćwiczeń z ciężarem.
 *
 * Zestawy omijają wyginanie pleców w łuk (superman, kobra, „krowa”), bo ból lędźwi po skokach, ataku i zagrywce
 * oraz po siedzeniu najczęściej nasila się właśnie przy odchylaniu. Wzmocnienie to stabilizacja tułowia w neutralnej
 * pozycji (dead bug, deska, bird dog) i pośladki; rozluźnienie to zgięcie (kolana do klatki, koci grzbiet)
 * i rozciąganie zginaczy bioder skróconych od siedzenia.
 */
object BackCare {
    const val RELIEF_TITLE = "Lędźwie po meczu · 8 min"
    const val STRENGTH_TITLE = "Lędźwie: wzmocnienie · 10 min"

    /** Zaraz po grze i następnego dnia: rozluźnienie w zgięciu, bez odchylania pleców. */
    val RELIEF: List<PlannedExercise> = listOf(
        PlannedExercise("Spokojny spacer (minuty)", 1, 5..10, null, null, 0),
        PlannedExercise("Przyciąganie kolan do klatki leżąc (powtórzenia po 10 s)", 1, 5..5, null, null, 0),
        PlannedExercise("Koci grzbiet", 1, 10..10, null, null, 0, note = "Tylko zaokrąglanie pleców, bez wyginania w dół."),
        PlannedExercise("Rozciąganie zginaczy bioder w wykroku (sekundy na stronę)", 2, 30..30, null, null, 0, note = "Najpierw podwiń miednicę, plecy bez łuku."),
    )

    /** 2–3 razy w tygodniu, gdy nie boli: stabilizacja tułowia w neutralnej pozycji i pośladki. */
    val STRENGTHEN: List<PlannedExercise> = listOf(
        PlannedExercise("Dead bug (na stronę)", 3, 8..8, null, "3-1-1", 30, note = "Lędźwie dociśnięte do podłogi."),
        PlannedExercise("Deska (sekundy)", 3, 20..30, null, null, 30, note = "Napięte pośladki."),
        PlannedExercise("Most biodrowy", 3, 12..12, null, "2-1-2", 30, note = "Na górze bez przeprostu: żebra w dół."),
        PlannedExercise("Bird dog (na stronę)", 2, 6..6, null, "2-2-2", 30),
    )

    fun relief(): StrengthWorkout = StrengthWorkout(RELIEF_TITLE, RELIEF)

    fun strengthen(): StrengthWorkout = StrengthWorkout(STRENGTH_TITLE, STRENGTHEN)

    /** Zamiany w sesjach siłowych: zginanie tułowia (brzuszki) i przeprost (superman) na stabilizację. */
    private val SWAPS: Map<String, PlannedExercise> = mapOf(
        "brzuszki" to PlannedExercise("McGill curl-up (powtórzenia po 8–10 s)", 3, 5..6, null, null, 30),
        "odwrotne brzuszki" to PlannedExercise("McGill curl-up (powtórzenia po 8–10 s)", 3, 5..6, null, null, 30),
        "superman" to PlannedExercise("Bird dog (na stronę)", 3, 8..10, null, "2-2-2", 30),
    )

    /** Ćwiczenia, w których lędźwie łatwo przejmują pracę: wskazówka zamiast zamiany. */
    private val CUES: Map<String, String> = mapOf(
        "martwy ciąg rumuński" to "Lędźwie: plecy neutralnie, schodź tylko do połowy goleni.",
        "martwy ciąg rumuński z hantlami" to "Lędźwie: plecy neutralnie, schodź tylko do połowy goleni.",
        "martwy ciąg rumuński z gumą" to "Lędźwie: plecy neutralnie, ruch z bioder.",
        "martwy ciąg rumuński na jednej nodze" to "Lędźwie: plecy neutralnie, możesz trzymać się ściany.",
        "wymachy hantlem" to "Lędźwie: na górze napnij pośladki, bez odchylania w tył.",
        "wyciskanie hantli nad głowę stojąc" to "Lędźwie: napnij pośladki i brzuch, bez odchylania; przy bólu siedząc z oparciem.",
        "wyciskanie gumą nad głowę" to "Lędźwie: napnij pośladki i brzuch, bez odchylania.",
        "wyciskanie arnolda" to "Lędźwie: napnij pośladki i brzuch, bez odchylania.",
        "unoszenie bioder z hantlem" to "Lędźwie: na górze bez przeprostu, żebra w dół.",
        "hip thrust ze sztangą" to "Lędźwie: na górze bez przeprostu, żebra w dół.",
        "wiosłowanie oburącz w opadzie" to "Lędźwie: przy bólu zamień na jednorącz z podparciem.",
        "wiosłowanie sztangą w opadzie" to "Lędźwie: przy bólu zamień na wiosłowanie z podparciem.",
    )

    /**
     * Sesja siłowa przy włączonej opcji: zamiany, wskazówki i brakujące ćwiczenia wzmacniające na koniec
     * (do 2 z [STRENGTHEN] w sesji, po 2 serie), żeby wzmocnienie lędźwi wchodziło do planu 2–3 razy w tygodniu bez osobnej sesji.
     */
    fun adjust(list: List<PlannedExercise>): List<PlannedExercise> {
        val used = list.map { ExerciseGuide.key(it.name) }.toMutableSet()
        val out = list.mapNotNull { e ->
            val k = ExerciseGuide.key(e.name)
            val swap = SWAPS[k]
            when {
                swap != null -> {
                    val sk = ExerciseGuide.key(swap.name)
                    if (sk in used) null else {
                        used += sk
                        swap.copy(sets = e.sets, note = "Zamiast: ${e.name.substringBefore(" (")} (lędźwie)")
                    }
                }
                CUES[k] != null -> e.copy(note = listOfNotNull(e.note, CUES[k]).joinToString(" · "))
                else -> e
            }
        }
        val covered = STRENGTHEN.count { ExerciseGuide.key(it.name) in used }
        val missing = STRENGTHEN.filter { ExerciseGuide.key(it.name) !in used }.take((MIN_CORE - covered).coerceAtLeast(0))
        return out + missing.map { it.copy(sets = 2, note = "Lędźwie" + (it.note?.let { n -> ": $n" } ?: "")) }
    }

    /** Tyle ćwiczeń wzmacniających ma mieć sesja siłowa; brakujące dokładamy na koniec. */
    private const val MIN_CORE = 2

    /**
     * Zestaw na ekranie „Dziś”: po meczu, dzień po nim albo gdy lędźwie bolą — rozluźnienie;
     * przy włączonej opcji w dzień bez treningu z ćwiczeniami — wzmocnienie. Null: nic nie pokazujemy.
     */
    fun suggestion(enabled: Boolean, day: PlannedDay, sore: Set<BodyArea>, matchYesterday: Boolean): StrengthWorkout? {
        val match = day.kind == DayKind.FIXED_SPORT || day.kind == DayKind.PERSONAL_TRAINING
        if (BodyArea.LOWER_BACK in sore) return relief()
        if (!enabled) return null
        if (match || matchYesterday) return relief()
        val covered = day.workout?.exercises.orEmpty().map { ExerciseGuide.key(it.name) }.toSet()
        if (STRENGTHEN.count { ExerciseGuide.key(it.name) in covered } >= MIN_CORE) return null
        return strengthen()
    }

    /** Wskazówki w planie dnia: kiedy zestaw, a gdy lędźwie bolą, spokojny ruch i granica, kiedy iść do lekarza. */
    fun annotate(day: PlannedDay, enabled: Boolean, sore: Set<BodyArea>, matchYesterday: Boolean): PlannedDay {
        val notes = mutableListOf<String>()
        if (BodyArea.LOWER_BACK in sore) {
            notes += "Lędźwie bolą: spacer i „$RELIEF_TITLE” pomagają bardziej niż leżenie. Dziś bez skoków i mocnego odchylania w tył. " +
                "Ból schodzący do nogi, drętwienie albo osłabienie nogi: do lekarza lub fizjoterapeuty."
        }
        if (enabled && (day.kind == DayKind.FIXED_SPORT || day.kind == DayKind.PERSONAL_TRAINING)) {
            notes += "Przed grą 5 min rozgrzewki, most biodrowy i dead bug. Po niej „$RELIEF_TITLE”, zanim usiądziesz na dłużej."
        } else if (enabled && matchYesterday && BodyArea.LOWER_BACK !in sore) {
            notes += "Dzień po meczu: „$RELIEF_TITLE”, bez kobry i mocnego odchylania w tył."
        }
        if (notes.isEmpty()) return day
        return day.copy(rationale = day.rationale + notes)
    }
}
