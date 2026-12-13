package com.mindosc.poueisai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.text.Normalizer

/**
 * Ακούει συνεχώς (foreground service, δουλεύει και με κλειδωμένη οθόνη).
 * Όταν ακούσει "πού είσαι" -> Responder φωνάζει "Εδώ! Εδώ! Εδώ!".
 */
class ListenService : Service() {

    companion object {
        const val ACTION_STOP = "stop"
        const val CHANNEL = "listen"
        const val NOTIF_ID = 1
        @Volatile var running = false
        @Volatile var status = ""
        var onStatus: ((String) -> Unit)? = null

        private val TRIGGERS = listOf("που εισαι", "πού είσαι", "pou eisai", "που εισε", "που ησαι")

        fun normalize(s: String): String {
            val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            return n.replace(Regex("\\p{Mn}+"), "")
                .replace("ς", "σ")
                .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        private val NORMALIZED_TRIGGERS by lazy { TRIGGERS.map { normalize(it) } }

        fun matches(text: String): Boolean {
            val t = normalize(text)
            return NORMALIZED_TRIGGERS.any { t.contains(it) }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var responder: Responder
    private var paused = false
    private var triggeredThisRound = false
    private val mutedStreams = intArrayOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)
    private var muted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        responder = Responder(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (!running) {
            running = true
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "poueisai:listen").apply {
                setReferenceCounted(false)
                acquire()
            }
            muteBeeps(true)
            setStatus("Ακούω… πες «πού είσαι»")
            startListening()
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Ακρόαση", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Πού είσαι — ακούω")
            .setContentText("Πες «πού είσαι» και θα απαντήσω")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Σταμάτα", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun createRecognizer(): SpeechRecognizer {
        if (Build.VERSION.SDK_INT >= 33 &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        ) {
            try {
                return SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } catch (_: Exception) { }
        }
        return SpeechRecognizer.createSpeechRecognizer(this)
    }

    private fun recognizerIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "el-GR")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 8000L)
    }

    private fun startListening() {
        if (!running || paused) return
        triggeredThisRound = false
        try {
            if (recognizer == null) {
                recognizer = createRecognizer().also { it.setRecognitionListener(listener) }
            }
            recognizer?.startListening(recognizerIntent())
        } catch (e: Exception) {
            resetRecognizer()
            restart(1500)
        }
    }

    private val restartRunnable = Runnable { startListening() }

    private fun restart(delay: Long) {
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, delay)
    }

    private fun resetRecognizer() {
        try { recognizer?.cancel() } catch (_: Exception) { }
        try { recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
    }

    private fun check(results: Bundle?) {
        if (triggeredThisRound || paused) return
        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
        if (list.any { matches(it) }) {
            triggeredThisRound = true
            trigger()
        }
    }

    private fun trigger() {
        paused = true
        handler.removeCallbacks(restartRunnable)
        try { recognizer?.cancel() } catch (_: Exception) { }
        setStatus("Εδώ! Εδώ! Εδώ!")
        responder.respond {
            handler.postDelayed({
                paused = false
                setStatus("Ακούω… πες «πού είσαι»")
                startListening()
            }, 1200)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) = check(partialResults)

        override fun onResults(results: Bundle?) {
            check(results)
            if (!paused) restart(150)
        }

        override fun onError(error: Int) {
            if (paused) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restart(150)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { resetRecognizer(); restart(1000) }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    setStatus("Χρειάζεται άδεια μικροφώνου")
                    stopSelf()
                }
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    setStatus("Χωρίς ίντερνετ: κατέβασε τα ελληνικά offline (δες οδηγίες)")
                    resetRecognizer(); restart(4000)
                }
                else -> { resetRecognizer(); restart(800) }
            }
        }
    }

    /** Κλείνει τα «μπιπ» του αναγνωριστή σε κάθε κύκλο. */
    private fun muteBeeps(mute: Boolean) {
        if (muted == mute) return
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        for (s in mutedStreams) {
            try {
                am.adjustStreamVolume(
                    s, if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0
                )
            } catch (_: Exception) { }
        }
        muted = mute
    }

    private fun setStatus(s: String) {
        status = s
        handler.post { onStatus?.invoke(s) }
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        resetRecognizer()
        responder.shutdown()
        muteBeeps(false)
        try { wakeLock?.release() } catch (_: Exception) { }
        status = "Σταματημένο"
        onStatus?.invoke(status)
        super.onDestroy()
    }
}
