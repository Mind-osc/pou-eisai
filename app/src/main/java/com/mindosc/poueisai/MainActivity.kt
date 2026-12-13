package com.mindosc.poueisai

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var toggle: Button
    private var responder: Responder? = null

    // Ένα μόνο κενό παντού (ισομετρικά): 24dp
    private val gap by lazy { dp(24) }
    private val orange = Color.parseColor("#FF5A1F")
    private val bg = Color.parseColor("#121212")
    private val card = Color.parseColor("#1E1E1E")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding(gap, gap, gap, gap)
        }

        val title = TextView(this).apply {
            text = "Πού είσαι;"
            textSize = 36f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        statusView = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.parseColor("#BBBBBB"))
            gravity = Gravity.CENTER
        }

        toggle = bigButton(orange, Color.WHITE).apply { setOnClickListener { onToggle() } }

        val test = bigButton(card, Color.WHITE).apply {
            text = "Δοκιμή ήχου"
            setOnClickListener {
                val r = responder ?: Responder(this@MainActivity).also { responder = it }
                // μικρή καθυστέρηση την 1η φορά για να ετοιμαστεί η φωνή
                postDelayed({ r.test() }, 400)
            }
        }

        val help = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#888888"))
            gravity = Gravity.CENTER
            text = "Πάτα «Ξεκίνα» και κλείδωσε το κινητό.\n" +
                "Πες «πού είσαι» και θα φωνάξει «Εδώ! Εδώ! Εδώ!»,\n" +
                "θα δονηθεί και θα αναβοσβήσει ο φακός."
        }

        listOf(title, statusView, toggle, test, help).forEachIndexed { i, v ->
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (i > 0) lp.topMargin = gap
            root.addView(v, lp)
        }
        setContentView(root)
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        ListenService.onStatus = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        ListenService.onStatus = null
    }

    override fun onDestroy() {
        responder?.shutdown()
        super.onDestroy()
    }

    private fun refresh() {
        val on = ListenService.running
        toggle.text = if (on) "Σταμάτα" else "Ξεκίνα"
        (toggle.background as GradientDrawable).setColor(if (on) card else orange)
        statusView.text = if (on) ListenService.status.ifEmpty { "Ακούω…" } else "Σταματημένο"
    }

    private fun onToggle() {
        if (ListenService.running) {
            startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP))
            toggle.postDelayed({ refresh() }, 300)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions()
            return
        }
        responder?.shutdown(); responder = null // ελευθέρωσε τη φωνή για την υπηρεσία
        startForegroundService(Intent(this, ListenService::class.java))
        askBatteryExemption()
        toggle.postDelayed({ refresh() }, 300)
    }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:$packageName"))
                )
            } catch (_: Exception) { }
        }
    }

    private fun bigButton(fill: Int, textColor: Int) = Button(this).apply {
        isAllCaps = false
        textSize = 20f
        setTextColor(textColor)
        stateListAnimator = null
        minHeight = dp(64)
        background = GradientDrawable().apply {
            cornerRadius = dp(32).toFloat()
            setColor(fill)
        }
        textAlignment = View.TEXT_ALIGNMENT_CENTER
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
