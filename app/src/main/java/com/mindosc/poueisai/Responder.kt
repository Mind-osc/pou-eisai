package com.mindosc.poueisai

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Φωνάζει «Εδώ! Εδώ! Εδώ!» στη μέγιστη ένταση (κανάλι ξυπνητηριού), δονεί και αναβοσβήνει τον φακό. */
class Responder(private val ctx: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var greek = false
    private var done: (() -> Unit)? = null
    private var savedAlarmVol = -1
    private var flashing = false

    init {
        tts = TextToSpeech(ctx) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val t = tts ?: return@TextToSpeech
                val r = t.setLanguage(Locale("el", "GR"))
                greek = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                t.setSpeechRate(0.95f)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == "last") handler.post { finish() }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        handler.post { finish() }
                    }
                })
                ttsReady = true
            }
        }
    }

    fun respond(onDone: () -> Unit) {
        done = onDone
        try {
            savedAlarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) { savedAlarmVol = -1 }
        vibrate()
        flashTorch()

        val t = tts
        if (ttsReady && greek && t != null) {
            val p = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM) }
            t.speak("Εδώ!", TextToSpeech.QUEUE_FLUSH, p, "1")
            t.playSilentUtterance(250, TextToSpeech.QUEUE_ADD, "s1")
            t.speak("Εδώ!", TextToSpeech.QUEUE_ADD, p, "2")
            t.playSilentUtterance(250, TextToSpeech.QUEUE_ADD, "s2")
            t.speak("Εδώ!", TextToSpeech.QUEUE_ADD, p, "last")
            handler.postDelayed({ finish() }, 8000) // ασφάλεια
        } else {
            beeps()
        }
    }

    /** Αν λείπει η ελληνική φωνή: 3 δυνατά μπιπ. */
    private fun beeps() {
        val tg = try { ToneGenerator(AudioManager.STREAM_ALARM, 100) } catch (_: Exception) { null }
        for (i in 0 until 3) {
            handler.postDelayed({ tg?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 400) }, i * 600L)
        }
        handler.postDelayed({ tg?.release(); finish() }, 2000)
    }

    private fun finish() {
        val cb = done ?: return
        done = null
        if (savedAlarmVol >= 0) {
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVol, 0) } catch (_: Exception) { }
            savedAlarmVol = -1
        }
        cb()
    }

    private fun vibrate() {
        try {
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 400), -1))
        } catch (_: Exception) { }
    }

    private fun flashTorch() {
        if (flashing) return
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = try {
            cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) { null } ?: return
        flashing = true
        for (i in 0 until 10) {
            handler.postDelayed({
                try { cm.setTorchMode(id, i % 2 == 0) } catch (_: Exception) { }
            }, i * 300L)
        }
        handler.postDelayed({
            try { cm.setTorchMode(id, false) } catch (_: Exception) { }
            flashing = false
        }, 3100)
    }

    /** Για το κουμπί «Δοκιμή». */
    fun test() = respond { }

    fun shutdown() {
        handler.removeCallbacksAndMessages(null)
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) { }
        tts = null
    }
}
