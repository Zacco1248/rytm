package com.zacco.rytm.wear.run

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.zacco.rytm.domain.run.Cue
import com.zacco.rytm.domain.run.CueType
import com.zacco.rytm.domain.run.Vibe
import java.util.Locale
import java.util.UUID

/**
 * Głos i wibracje trenera. Mowa idzie do słuchawek Bluetooth, jeśli są połączone, a bez nich z głośnika zegarka;
 * muzykę na chwilę ściszamy (audio focus „duck”). Bez polskiego głosu na zegarku zostają wibracje i napis.
 */
class CoachVoice(context: Context) {

    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    @Volatile private var ready = false
    private var pending = 0

    private val tts: TextToSpeech = TextToSpeech(app) { status ->
        ready = status == TextToSpeech.SUCCESS && setPolish()
        RunStore.updateLive { it.copy(voiceReady = ready) }
        if (!ready) Log.i(TAG, "Brak polskiego głosu (status $status, silnik ${engine()})")
    }

    /** Sprawdzenie przed biegiem: wibracja biegu i zdanie testowe. */
    fun test() {
        play(Cue(CueType.SEGMENT, "Test głosu. Tak będę mówić w trakcie biegu.", Vibe.RUN, speak = true), voiceOn = true)
    }

    /** Silnik mowy na zegarku (do opisu problemu), np. com.samsung.SMT albo com.google.android.tts. */
    fun engine(): String? = runCatching { tts.defaultEngine }.getOrNull()

    private fun setPolish(): Boolean {
        val pl = Locale.forLanguageTag("pl-PL")
        val result = runCatching { tts.setLanguage(pl) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (result < TextToSpeech.LANG_AVAILABLE) return false
        tts.setAudioAttributes(attributes)
        tts.setSpeechRate(1.05f)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = release()
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = release()
        })
        return true
    }

    @Synchronized
    private fun release() {
        pending = (pending - 1).coerceAtLeast(0)
        if (pending == 0) audio.abandonAudioFocusRequest(focus)
    }

    fun play(cue: Cue, voiceOn: Boolean) {
        vibrate(cue.vibe)
        if (voiceOn && cue.speak && ready) speak(cue.text)
    }

    @Synchronized
    private fun speak(text: String) {
        if (pending == 0) audio.requestAudioFocus(focus)
        pending++
        val r = tts.speak(text, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
        if (r != TextToSpeech.SUCCESS) release()
    }

    private fun vibrate(v: Vibe) {
        val pattern = when (v) {
            Vibe.RUN -> longArrayOf(0, 500, 200, 500)
            Vibe.WALK -> longArrayOf(0, 150, 120, 150, 120, 150)
            Vibe.WARN -> longArrayOf(0, 250, 150, 250)
            Vibe.TICK -> longArrayOf(0, 90)
            Vibe.DONE -> longArrayOf(0, 900)
        }
        runCatching {
            val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
                app.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    fun shutdown() {
        runCatching { tts.stop(); tts.shutdown() }
        audio.abandonAudioFocusRequest(focus)
    }

    private companion object {
        const val TAG = "RytmRun"
    }
}
