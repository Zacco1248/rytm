package com.zacco.rytm.wear.run

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.run.RunCoach
import com.zacco.rytm.domain.run.RunLog
import com.zacco.rytm.domain.run.RunMode
import com.zacco.rytm.domain.run.RunPlace
import com.zacco.rytm.domain.run.RunScoring
import com.zacco.rytm.domain.run.RunSettings
import com.zacco.rytm.domain.run.RunState
import com.zacco.rytm.domain.run.RunWatchPlan
import com.zacco.rytm.domain.run.SegmentKind
import com.zacco.rytm.wear.ui.Body
import com.zacco.rytm.wear.ui.Label
import com.zacco.rytm.wear.ui.Labels
import com.zacco.rytm.wear.ui.ScreenColumn
import com.zacco.rytm.wear.ui.Stepper
import com.zacco.rytm.wear.ui.Title
import com.zacco.rytm.wear.ui.ToggleChip
import com.zacco.rytm.wear.ui.ToggleGrid
import com.zacco.rytm.wear.ui.WideButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private fun runPermissions(outdoor: Boolean): Array<String> = buildList {
    add(if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEART_RATE" else Manifest.permission.BODY_SENSORS)
    add(Manifest.permission.ACTIVITY_RECOGNITION)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    if (outdoor) {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
}.toTypedArray()

/** Bóle do zaznaczenia po biegu: te, przy których program cofa krok, i uda. */
private val PAIN_AREAS = listOf(BodyArea.LOWER_BACK, BodyArea.KNEES, BodyArea.CALVES, BodyArea.ANKLES, BodyArea.THIGHS)

/** Bieg z trenerem: start (tryb, miejsce, z kimś), prowadzenie na żywo i ocena po biegu. */
@Composable
fun RunFlow(rawPlan: String?, onExit: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val run by RunStore.observe(context).collectAsStateWithLifecycle()
    val live by RunStore.live().collectAsStateWithLifecycle()
    var finishing by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val plan = remember(rawPlan) { RunStore.planOrDefault(rawPlan) }

    val r = run
    when {
        r == null -> SetupScreen(plan, live, onStart = { settings ->
            RunStore.start(context, plan, settings)
            finishing = false
            RunService.start(context)
        }, onBack = {
            RunService.stop(context)
            onExit()
        })
        finishing || r.finished -> FinishScreen(
            r, live,
            onSave = { rpe, pain ->
                scope.launch {
                    RunStore.finish(context, rpe, pain)
                    RunService.stop(context)
                    finishing = false
                    onExit()
                }
            },
            onBack = if (r.finished) null else ({ finishing = false }),
            onDiscard = {
                RunStore.clear(context)
                RunService.stop(context)
                finishing = false
                onExit()
            },
        )
        else -> LiveScreen(r, live, onFinish = { finishing = true })
    }
}

@Composable
private fun SetupScreen(plan: RunWatchPlan, live: LiveRun, onStart: (RunSettings) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var settings by remember { mutableStateOf(RunStore.lastSettings(context, plan)) }
    val outdoor = settings.place == RunPlace.OUTDOOR
    val session = plan.plan(settings.mode)
    var asked by rememberSaveable { mutableStateOf(false) }

    // Zgody najpierw, potem rozgrzanie GPS i tętna, zanim ruszysz.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        RunService.prepare(context, outdoor)
    }
    LaunchedEffect(outdoor) {
        if (!asked) {
            asked = true
            permissions.launch(runPermissions(outdoor))
        } else {
            RunService.prepare(context, outdoor)
        }
    }

    ScreenColumn {
        Label("Krok ${plan.step}/${plan.totalSteps} · do 5 km")
        Title(session.title)
        Body("${session.totalMin} min z rozgrzewką i schłodzeniem")
        plan.why?.let { Label(it) }
        if (plan.ranYesterday) Label("Wczoraj był bieg: dziś lepiej przerwa.")
        Label("Tryb")
        ChipRow(
            { m -> ToggleChip("Ciągiem", settings.mode == RunMode.CONTINUOUS, m) { settings = settings.copy(mode = RunMode.CONTINUOUS) } },
            { m -> ToggleChip("Odcinki", settings.mode == RunMode.INTERVALS, m) { settings = settings.copy(mode = RunMode.INTERVALS) } },
        )
        Label("Gdzie")
        ChipRow(
            { m -> ToggleChip("Dwór", outdoor, m) { settings = settings.copy(place = RunPlace.OUTDOOR) } },
            { m -> ToggleChip("Bieżnia", !outdoor, m) { settings = settings.copy(place = RunPlace.TREADMILL, autoPause = false) } },
        )
        Label("Z kim")
        ChipRow(
            { m -> ToggleChip("Sam", !settings.withPartner, m) { settings = settings.copy(withPartner = false) } },
            { m -> ToggleChip("Z kimś", settings.withPartner, m) { settings = settings.copy(withPartner = true) } },
        )
        if (settings.withPartner) Label("Głos tylko przy zmianach, reszta wibracją. Tętno pilnuje jak zwykle.")
        ChipRow(
            { m -> ToggleChip(if (settings.voice) "Głos ✓" else "Głos ✗", settings.voice, m) { settings = settings.copy(voice = !settings.voice) } },
            { m -> ToggleChip(if (settings.autoPause) "Autopauza ✓" else "Autopauza ✗", settings.autoPause, m) { settings = settings.copy(autoPause = !settings.autoPause) } },
        )
        if (settings.voice && live.voiceReady == false) Label("Brak polskiego głosu na zegarku: tylko wibracje.")
        Label("Granica spokojnego tętna: ${plan.zones.easyTop}, marsz od ${plan.zones.walkAt}")
        val gps = when {
            !outdoor -> null
            live.gps == GpsStatus.READY -> "GPS gotowy"
            live.gps == GpsStatus.LOST -> "Brak GPS: dystans z kroków"
            else -> "Szukam GPS…"
        }
        WideButton("Start", { onStart(settings) }, secondary = listOfNotNull(gps, live.hr?.let { "♥ $it" }).joinToString(" · ").ifBlank { null })
        WideButton("Wróć", onBack, tonal = true)
    }
}

@Composable
private fun ChipRow(left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        left(Modifier.weight(1f))
        right(Modifier.weight(1f))
    }
}

private val RUN_GREEN = Color(0xFF4CD964)
private val WALK_BLUE = Color(0xFF5AC8FA)
private val EASY_AMBER = Color(0xFFFFCC00)
private val ZONE_COLORS = listOf(Color(0xFF9E9E9E), Color(0xFF5AC8FA), Color(0xFF4CD964), Color(0xFFFF9500), Color(0xFFFF3B30))

@Composable
private fun LiveScreen(r: RunState, live: LiveRun, onFinish: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val phase = r.phase
    val color = when (phase) {
        SegmentKind.RUN -> RUN_GREEN
        SegmentKind.WALK -> WALK_BLUE
        else -> EASY_AMBER
    }
    ScreenColumn {
        val head = when {
            r.paused -> "PAUZA"
            r.autoPaused -> "STOP · czas stoi"
            phase == SegmentKind.RUN -> "BIEG"
            phase == SegmentKind.WALK && r.segment?.kind == SegmentKind.RUN -> "MARSZ · przerwa"
            phase == SegmentKind.WALK -> "MARSZ"
            phase == SegmentKind.WARMUP -> "ROZGRZEWKA"
            else -> "SCHŁODZENIE"
        }
        Text(head, style = MaterialTheme.typography.titleMedium, color = color, textAlign = TextAlign.Center)
        val left = r.distanceLeftM()?.let { "%.2f km".format(Locale.ROOT, it / 1000.0).replace('.', ',') } ?: r.segmentLeftSec()?.let(::clock) ?: ""
        Text(left, style = MaterialTheme.typography.displayMedium, textAlign = TextAlign.Center)
        if (r.runSegmentsTotal > 1 && r.segment?.kind != SegmentKind.WARMUP) Label("Bieg ${r.runSegmentNo}/${r.runSegmentsTotal}")
        val hr = live.hr
        if (hr != null) {
            val z = r.zones.zone(hr)
            Text("♥ $hr · strefa $z", style = MaterialTheme.typography.titleLarge, color = ZONE_COLORS[z - 1], textAlign = TextAlign.Center)
        } else {
            Label("♥ czekam na tętno")
        }
        val pace = live.paceSecPerKm?.takeIf { r.settings.place == RunPlace.OUTDOOR && phase == SegmentKind.RUN }?.let { RunCoach.paceText(it.toInt()) + " /km" }
        Body(listOfNotNull(pace, "%.2f km".format(Locale.ROOT, r.distanceM / 1000).replace('.', ','), clock(((now - r.startedAtMs) / 1000).toInt())).joinToString(" · "))
        r.lastCue?.takeIf { c -> r.lastCueMs?.let { now - it < 12_000 } == true && c.text.isNotBlank() }?.let { Label(it.text) }

        if (r.segment?.kind == SegmentKind.RUN) {
            if (r.walkBreak) {
                WideButton("Biegnę", { RunStore.update(context) { RunCoach.runNow(it) } })
            } else {
                WideButton("Marsz teraz", { RunStore.update(context) { RunCoach.walkNow(it, System.currentTimeMillis()) } }, secondary = "np. pod górę, kolka", tonal = true)
            }
        }
        WideButton(if (r.paused) "Wznów" else "Pauza", { RunStore.update(context) { RunCoach.pause(it, !it.paused) } }, tonal = !r.paused)
        WideButton("Pomiń odcinek", { RunStore.skip(context) }, tonal = true)
        WideButton("Zakończ", onFinish, tonal = true)
    }
}

@Composable
private fun FinishScreen(
    r: RunState,
    live: LiveRun,
    onSave: (Int, Set<BodyArea>) -> Unit,
    onBack: (() -> Unit)?,
    onDiscard: () -> Unit,
) {
    var rpe by rememberSaveable(r.id) { mutableIntStateOf(5) }
    var pain by remember(r.id) { mutableStateOf(emptySet<BodyArea>()) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val preview = remember(r, rpe, pain) { RunLog.of(RunCoach.end(r, System.currentTimeMillis()), rpe, pain, live.kcal) }
    val score = remember(preview) { RunScoring.score(preview) }
    ScreenColumn {
        Title(if (r.finished) "Koniec biegu" else "Zakończyć bieg?")
        Body(
            listOfNotNull(
                Labels.minutes((preview.durationMin)),
                preview.distanceM?.let { "%.2f km".format(Locale.ROOT, it / 1000).replace('.', ',') },
                preview.avgHr?.let { "śr. ♥ $it" },
                live.kcal?.let { "$it kcal" },
            ).joinToString(" · "),
        )
        Body("Bieg ${clock(preview.runSec)}" + if (preview.walkBreaks > 0) " · marsz ${preview.walkBreaks}× ${clock(preview.walkBreakSec)}" else "")
        Label("Ocena wykonania ${score.execution}/100" + (score.hrControl?.let { " · tętno w normie $it%" } ?: ""))
        Label("Jak ciężko było?")
        Stepper(rpe, 1..10, { rpe = it })
        Body(Labels.rpe(rpe))
        Label("Coś boli? (zaznacz)")
        ToggleGrid(PAIN_AREAS, pain, ::painLabel) { a -> pain = if (a in pain) pain - a else pain + a }
        WideButton("Zapisz", { onSave(rpe, pain) }, secondary = if (pain.isEmpty()) "nic nie boli" else null)
        onBack?.let { WideButton("Wróć do biegu", it, tonal = true) }
        if (confirmDiscard) {
            WideButton("Na pewno wyrzucić?", onDiscard, secondary = "bieg nie zostanie zapisany", tonal = true)
        } else {
            WideButton("Wyrzuć bieg", { confirmDiscard = true }, tonal = true)
        }
    }
}

private fun painLabel(a: BodyArea): String = when (a) {
    BodyArea.LOWER_BACK -> "Lędźwie"
    BodyArea.KNEES -> "Kolana"
    BodyArea.CALVES -> "Łydki"
    BodyArea.ANKLES -> "Kostki/stopy"
    BodyArea.THIGHS -> "Uda"
    else -> a.name
}

private fun clock(sec: Int): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}
