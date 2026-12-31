package com.zacco.rytm.phone.today

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.zacco.rytm.domain.coach.RunToday
import com.zacco.rytm.domain.run.MetricSource
import com.zacco.rytm.domain.run.RunCoach
import com.zacco.rytm.domain.run.RunLog
import com.zacco.rytm.domain.run.RunMode
import com.zacco.rytm.domain.run.RunPlace
import com.zacco.rytm.domain.run.RunProgram
import com.zacco.rytm.domain.run.RunVerdict
import com.zacco.rytm.phone.ui.components.Bar
import com.zacco.rytm.phone.ui.components.CardHeader
import com.zacco.rytm.phone.ui.components.CardLabel
import com.zacco.rytm.phone.ui.components.Divider
import com.zacco.rytm.phone.ui.components.RytmCard
import com.zacco.rytm.phone.ui.components.RytmIcons
import com.zacco.rytm.phone.ui.components.SmallText
import com.zacco.rytm.phone.ui.theme.Rytm
import java.util.Locale

/**
 * Trener biegania na ekranie „Dziś”: kolejny krok programu (obie wersje), postęp do 5 km,
 * podsumowanie ostatniego biegu z ocenami i wydolność. Sam bieg prowadzi zegarek.
 */
@Composable
fun RunCard(r: RunToday) {
    val c = Rytm.colors
    val p = r.progress
    var open by rememberSaveable { mutableStateOf(false) }
    RytmCard {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Zwiń" else "Pokaż szczegóły") { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                CardLabel(if (p.goalReached) "Bieg · 5 km zrobione" else "Bieg · krok ${p.step}/${RunProgram.totalSteps} do 5 km")
                Text(p.suggested.title, style = Rytm.type.bodyStrong, color = c.ink)
                SmallText(
                    "${p.suggested.totalMin} min z rozgrzewką · " +
                        (if (p.suggestedMode == RunMode.CONTINUOUS) "łatwiej: ${p.intervals.title}" else "ciągiem: ${p.continuous.title}"),
                )
            }
            Icon(RytmIcons.chevron, contentDescription = null, tint = c.muted, modifier = Modifier.size(20.dp))
        }
        Bar(((p.step - 1).toFloat() / (RunProgram.totalSteps - 1)).coerceIn(0f, 1f), c.accent)
        p.reasons.take(if (open) 4 else 1).forEach { SmallText(it) }
        SmallText("Start na zegarku: „Bieg z trenerem”. Spokojne tętno do ${r.zones.easyTop}, marsz od ${r.zones.walkAt}.")
        if (!r.inPlan) SmallText("Bieganie nie jest wybrane w profilu, więc biegów nie ma w planie tygodnia.", color = c.warn)

        p.lastRun?.let { last -> LastRun(last, r, p.lastVerdict) }

        r.vo2max?.let { v ->
            Divider()
            val src = if (v.source == MetricSource.SAMSUNG) "z Samsung Health" else "szacunek Rytmu"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("VO2max", style = Rytm.type.small, color = c.ink)
                Text(String.format(Locale.ROOT, "%.1f", v.value).replace('.', ',') + " · $src", style = Rytm.type.small, color = c.muted)
            }
        }
        if (open) {
            CardHeader(
                "Jak to działa",
                help = "Program liczy zaliczone biegi, nie tygodnie: bieg lekki (RPE do 6), cały i bez bólu daje krok dalej, RPE 7 powtórkę, " +
                    "RPE 8+, ból lędźwi, kolan, łydek albo kostek krok w tył. Przerwa ponad 7 dni cofa o krok, ponad 14 o dwa. " +
                    "„Ciągiem”: biegniesz bardzo wolno, a zegarek każe iść, gdy tętno za długo jest za wysokie. „Odcinki”: stałe przerwy na marsz. " +
                    "Ocena wykonania (0–100) to ile planu zrobione i ile biegu w spokojnym tętnie. Metry na uderzenie serca rosną razem z formą. " +
                    "VO2max: z Samsung Health, jeśli zegarek zapisuje go do Health Connect; inaczej szacunek z tempa i tętna w biegu (wzór ACSM) albo ze spoczynku.",
            )
        }
    }
}

@Composable
private fun LastRun(last: RunLog, r: RunToday, verdict: RunVerdict?) {
    val c = Rytm.colors
    Divider()
    val when_ = com.zacco.rytm.phone.app.Format.dayLong(last.date)
    Text("Ostatni bieg · $when_" + if (last.external) " · Samsung Health" else "", style = Rytm.type.small, color = c.ink)
    SmallText(
        listOfNotNull(
            "${last.durationMin} min",
            last.distanceM?.let { String.format(Locale.ROOT, "%.2f km", it / 1000).replace('.', ',') },
            last.runPaceSecPerKm?.let { RunCoach.paceText(it) + " /km" },
            last.avgHr?.let { "śr. ♥ $it" },
            last.rpe?.let { "RPE $it" },
            if (last.withPartner) "z kimś" else null,
            if (last.place == RunPlace.TREADMILL) "bieżnia" else null,
        ).joinToString(" · "),
    )
    r.lastScore?.let { s ->
        SmallText(
            listOfNotNull(
                "Wykonanie ${s.execution}/100",
                s.hrControl?.let { "tętno w normie $it%" },
                s.metersPerBeat?.let { String.format(Locale.ROOT, "%.2f m/uderzenie", it).replace('.', ',') },
            ).joinToString(" · "),
            color = c.ink,
        )
    }
    r.lastInsights.forEach { SmallText(it) }
    when (verdict) {
        RunVerdict.ADVANCE -> SmallText("✓ Krok zaliczony", color = c.good)
        RunVerdict.REPEAT -> SmallText("↻ Następnym razem powtórka kroku", color = c.warn)
        RunVerdict.STEP_BACK -> SmallText(if (last.step == 1) "↻ Zostajemy przy kroku 1" else "← Krok w tył", color = c.bad)
        null -> Unit
    }
}
