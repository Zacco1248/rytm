package com.zacco.rytm.wear.run

import android.content.Context
import android.util.Log
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.run.Cue
import com.zacco.rytm.domain.run.RunCoach
import com.zacco.rytm.domain.run.RunLog
import com.zacco.rytm.domain.run.RunMode
import com.zacco.rytm.domain.run.RunPlace
import com.zacco.rytm.domain.run.RunProgram
import com.zacco.rytm.domain.run.RunSettings
import com.zacco.rytm.domain.run.RunState
import com.zacco.rytm.domain.run.RunWatchPlan
import com.zacco.rytm.domain.run.RunZones
import com.zacco.rytm.sync.WatchEvent
import com.zacco.rytm.wear.data.WatchStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.util.UUID

/** Sygnał GPS przed startem i w trakcie. */
enum class GpsStatus { OFF, SEARCHING, READY, LOST }

/** Najnowsze dane z Health Services. */
data class LiveRun(
    val hr: Int? = null,
    val speedMps: Double? = null,
    val distanceM: Double? = null,
    val kcal: Int? = null,
    val cadence: Int? = null,
    /** Health Services wstrzymało trening (autopauza albo pauza). */
    val hsPaused: Boolean = false,
    val gps: GpsStatus = GpsStatus.OFF,
    /** Czy zegarek ma polski głos (null: jeszcze sprawdzamy). */
    val voiceReady: Boolean? = null,
    /** Tętno z zapasowego czujnika, bo Health Services go nie podaje. */
    val hrFromSensor: Boolean = false,
    /** Problem z treningiem w Health Services, pokazywany na ekranie biegu. */
    val hsProblem: String? = null,
) {
    val paceSecPerKm: Double? get() = speedMps?.takeIf { it > 0.3 }?.let { 1000.0 / it }
}

/**
 * Trwający bieg na zegarku. Stan zapisujemy co kilka sekund i przy każdej zmianie odcinka,
 * bo system potrafi zabić proces; po restarcie usługa podejmuje bieg od zapisanego miejsca.
 */
object RunStore {

    private const val TAG = "RytmRun"
    private const val PREFS = "run"
    private const val KEY_STATE = "state"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_HS = "hs-run"
    private const val KEY_ISSUES = "issues"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val state = MutableStateFlow<RunState?>(null)
    private val live = MutableStateFlow(LiveRun())
    private val cues = MutableStateFlow<List<Cue>>(emptyList())
    @Volatile private var loaded = false
    private var lastSavedMs = 0L

    fun observe(context: Context): StateFlow<RunState?> {
        load(context)
        return state.asStateFlow()
    }

    fun current(context: Context): RunState? {
        load(context)
        return state.value
    }

    fun live(): StateFlow<LiveRun> = live.asStateFlow()

    /** Ostatnia sekunda trenera policzona przez usługę (0: usługa jeszcze nie ruszyła). */
    @Volatile var serviceTickMs = 0L
        private set

    /** Ostatnia sekunda trenera policzona przez kogokolwiek (usługę albo ekran, gdy usługa nie działa). */
    @Volatile var lastTickMs = 0L
        private set

    /** Licznik paczek z Health Services (po restarcie: czy trening w Health Services nadal trwa). */
    @Volatile var updates = 0L
        private set

    fun updateLive(change: (LiveRun) -> LiveRun) {
        live.value = change(live.value)
    }

    fun onHsUpdate(change: (LiveRun) -> LiveRun) {
        updates++
        updateLive(change)
    }

    /** Id biegu, dla którego wystartował trening w Health Services. */
    fun hsStartedFor(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HS, null)

    fun markHsStarted(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_HS, id).apply()
    }

    /** Komunikaty do odegrania; usługa je zabiera i czyści. */
    fun pendingCues(): StateFlow<List<Cue>> = cues.asStateFlow()

    fun takeCues(): List<Cue> = cues.value.also { cues.value = emptyList() }

    /** Plan z telefonu, a bez niego (bieganie wyłączone w profilu) pierwszy krok programu. */
    fun planOrDefault(raw: String?): RunWatchPlan = RunWatchPlan.decode(raw) ?: RunWatchPlan(
        step = 1,
        totalSteps = RunProgram.totalSteps,
        suggestedMode = RunMode.CONTINUOUS,
        continuous = RunProgram.session(1, RunMode.CONTINUOUS),
        intervals = RunProgram.session(1, RunMode.INTERVALS),
        zones = RunZones.of(190, null),
        why = "Włącz bieganie w profilu na telefonie, żeby Rytm prowadził program.",
    )

    fun lastSettings(context: Context, plan: RunWatchPlan): RunSettings {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SETTINGS, null)
        val saved = raw?.let { runCatching { json.decodeFromString(RunSettings.serializer(), it) }.getOrNull() }
        // Tryb za każdym razem z podpowiedzi trenera; miejsce, głos, autopauza i „z kimś” z ostatniego biegu.
        return (saved ?: RunSettings(place = if (plan.treadmill) RunPlace.TREADMILL else RunPlace.OUTDOOR)).copy(mode = plan.suggestedMode)
    }

    fun start(context: Context, plan: RunWatchPlan, settings: RunSettings, nowMs: Long = System.currentTimeMillis()): RunState {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SETTINGS, json.encodeToString(RunSettings.serializer(), settings)).apply()
        val (s, c) = RunCoach.start("run-" + UUID.randomUUID(), plan.plan(settings.mode), settings, plan.zones, plan.easyPaceSecPerKm, nowMs)
        live.value = live.value.copy(hr = null, speedMps = null, distanceM = null, kcal = null, cadence = null, hsPaused = false, hrFromSensor = false, hsProblem = null)
        serviceTickMs = 0L
        write(context, s, force = true)
        cues.value = cues.value + c
        return s
    }

    /** Sekunda biegu: wywoływana przez usługę. */
    fun tick(context: Context, nowMs: Long = System.currentTimeMillis(), fromService: Boolean = true) {
        lastTickMs = nowMs
        if (fromService) serviceTickMs = nowMs
        val s = current(context) ?: return
        if (s.finished) return
        val l = live.value
        val (next, c) = RunCoach.tick(s, nowMs, l.hr, l.distanceM, l.paceSecPerKm, moving = !l.hsPaused)
        if (c.isNotEmpty()) cues.value = cues.value + c
        write(context, next, force = c.isNotEmpty() || next.finished)
    }

    fun update(context: Context, change: (RunState) -> RunState) {
        val s = current(context) ?: return
        write(context, change(s), force = true)
    }

    fun skip(context: Context) {
        val s = current(context) ?: return
        val (next, c) = RunCoach.skip(s, System.currentTimeMillis())
        cues.value = cues.value + c
        write(context, next, force = true)
    }

    /** Wysyła bieg na telefon (Data Layer dostarczy go także później) i czyści stan. */
    suspend fun finish(context: Context, rpe: Int?, pain: Set<BodyArea>) {
        val s = current(context) ?: return
        val ended = RunCoach.end(s, System.currentTimeMillis())
        val log = RunLog.of(ended, rpe, pain, live.value.kcal)
        WatchStore.send(context, WatchEvent.RunDone(WatchStore.today(), log.id, RunLog.encode(log)))
        clear(context)
    }

    /**
     * Zapisuje problem (zgody, usługa, Health Services), żeby był widoczny na zegarku także po biegu:
     * bez kabla nie da się czytać logów, więc zegarek sam mówi, co poszło nie tak.
     */
    fun report(context: Context, text: String) {
        Log.w(TAG, text)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = prefs.getString(KEY_ISSUES, null)?.lines()?.filter { it.isNotBlank() }.orEmpty()
        if (old.lastOrNull()?.substringAfter('|') == text) return
        val line = "${System.currentTimeMillis()}|${text.replace('\n', ' ')}"
        prefs.edit().putString(KEY_ISSUES, (old + line).takeLast(MAX_ISSUES).joinToString("\n")).apply()
    }

    /** Ostatnie problemy, od najnowszego: godzina i opis. */
    fun issues(context: Context): List<Pair<Long, String>> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ISSUES, null)
            ?.lines()?.mapNotNull { l -> l.substringBefore('|').toLongOrNull()?.let { it to l.substringAfter('|') } }
            ?.reversed().orEmpty()

    fun clearIssues(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ISSUES).apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_STATE).remove(KEY_HS).apply()
        state.value = null
        cues.value = emptyList()
        live.value = LiveRun(voiceReady = live.value.voiceReady)
        serviceTickMs = 0L
    }

    private fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATE, null)
            state.value = raw?.let {
                runCatching { json.decodeFromString(RunState.serializer(), it) }
                    .onFailure { e -> Log.w(TAG, "Nie odczytano biegu", e) }
                    .getOrNull()
            }
            loaded = true
        }
    }

    private fun write(context: Context, s: RunState, force: Boolean) {
        load(context)
        state.value = s
        val now = System.currentTimeMillis()
        if (force || now - lastSavedMs >= SAVE_EVERY_MS) {
            lastSavedMs = now
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_STATE, json.encodeToString(RunState.serializer(), s))
                .apply()
        }
    }

    private const val SAVE_EVERY_MS = 5_000L
    private const val MAX_ISSUES = 8
}
