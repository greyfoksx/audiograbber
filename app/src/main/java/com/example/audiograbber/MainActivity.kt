package com.example.audiograbber

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private lateinit var dotView: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var timerView: TextView
    private lateinit var cardM4a: LinearLayout
    private lateinit var cardWav: LinearLayout
    private lateinit var titleM4a: TextView
    private lateinit var subM4a: TextView
    private lateinit var titleWav: TextView
    private lateinit var subWav: TextView
    private lateinit var trimSwitch: Switch
    private lateinit var btnRecord: TextView
    private lateinit var btnSub: TextView

    private var fmt = "m4a"
    private var trimOn = true

    private val prefs by lazy { getSharedPreferences("ag", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var timerRunnable: Runnable? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { refreshUi() }
    }

    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            prefs.edit().putString("fmt", fmt).putBoolean("trim", trimOn)
                .putLong("start_ts", System.currentTimeMillis()).apply()
            ContextCompat.startForegroundService(this,
                Intent(this, RecordService::class.java).apply {
                    putExtra("RESULT_CODE", r.resultCode)
                    putExtra("DATA", r.data)
                    putExtra(RecordService.EXTRA_FORMAT, fmt)
                    putExtra(RecordService.EXTRA_TRIM, trimOn)
                })
        } else {
            Toast.makeText(this, "Нет разрешения", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- helpers ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun panelBg(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(20).toFloat()
        setColor(Color.parseColor("#1C2030"))
        setStroke(dp(1), Color.parseColor("#2A3045"))
    }

    private fun cardBg(selected: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16).toFloat()
        setColor(Color.parseColor(if (selected) "#252B45" else "#1C2030"))
        setStroke(dp(if (selected) 2 else 1),
            Color.parseColor(if (selected) "#7C5CFF" else "#2A3045"))
    }

    private fun btnBg(mode: String): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18).toFloat()
        when (mode) {
            "rec" -> {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(Color.parseColor("#FF5D73"), Color.parseColor("#C81E3A"))
            }
            "proc" -> setColor(Color.parseColor("#3A415A"))
            else -> {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(Color.parseColor("#7C5CFF"), Color.parseColor("#4D7CFE"))
            }
        }
    }

    private fun iconBg(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        orientation = GradientDrawable.Orientation.TL_BR
        colors = intArrayOf(Color.parseColor("#7C5CFF"), Color.parseColor("#00E0B8"))
    }

    private fun formatTime(s: Long): String {
        return String.format("%02d:%02d", s / 60, s % 60)
    }

    // ---------- UI ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            window.statusBarColor = Color.parseColor("#0F111A")
            window.navigationBarColor = Color.parseColor("#0F111A")
        } catch (_: Exception) {}

        fmt = prefs.getString("fmt", "m4a") ?: "m4a"
        trimOn = prefs.getBoolean("trim", true)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F111A"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        scroll.addView(root)

        // header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = TextView(this).apply {
            text = "🎙️"
            textSize = 28f
            gravity = Gravity.CENTER
            background = iconBg()
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
        }
        header.addView(icon)
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(16) }
        }
        titleBox.addView(TextView(this).apply {
            text = "AudioGrabber"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        titleBox.addView(TextView(this).apply {
            text = "Захват системного звука • Android 10+"
            textSize = 13f
            setTextColor(Color.parseColor("#8A90A6"))
        })
        header.addView(titleBox)
        root.addView(header)

        // status card
        val cardStatus = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = panelBg()
            setPadding(dp(18), dp(18), dp(18), dp(18))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(22) }
        }
        val dotRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dotView = TextView(this).apply {
            text = "● "
            textSize = 14f
            setTextColor(Color.parseColor("#00E676"))
        }
        dotRow.addView(dotView)
        statusTitle = TextView(this).apply {
            text = "Готов к записи"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        dotRow.addView(statusTitle)
        cardStatus.addView(dotRow)

        statusSub = TextView(this).apply {
            text = "Выберите формат и нажмите запись"
            textSize = 13f
            setTextColor(Color.parseColor("#8A90A6"))
            setPadding(0, dp(6), 0, 0)
        }
        cardStatus.addView(statusSub)

        timerView = TextView(this).apply {
            text = "00:00"
            textSize = 40f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(0, dp(10), 0, dp(4))
        }
        cardStatus.addView(timerView)
        root.addView(cardStatus)

        // format label
        root.addView(TextView(this).apply {
            text = "ФОРМАТ ЗАПИСИ"
            textSize = 12f
            setTextColor(Color.parseColor("#8A90A6"))
            setLetterSpacing(0.15f)
            setPadding(0, dp(24), 0, dp(10))
        })

        // format cards
        val rowFmt = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        cardM4a = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
            isClickable = true; isFocusable = true
            setOnClickListener { selectFormat("m4a") }
        }
        titleM4a = TextView(this).apply {
            text = "M4A"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        }
        subM4a = TextView(this).apply {
            text = "AAC • 192 kbps\n~1.4 МБ/мин"; textSize = 11f
            gravity = Gravity.CENTER; setTextColor(Color.parseColor("#8A90A6"))
        }
        cardM4a.addView(titleM4a); cardM4a.addView(subM4a)

        cardWav = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) }
            isClickable = true; isFocusable = true
            setOnClickListener { selectFormat("wav") }
        }
        titleWav = TextView(this).apply {
            text = "WAV"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        }
        subWav = TextView(this).apply {
            text = "PCM • 16-bit\n~10 МБ/мин"; textSize = 11f
            gravity = Gravity.CENTER; setTextColor(Color.parseColor("#8A90A6"))
        }
        cardWav.addView(titleWav); cardWav.addView(subWav)

        rowFmt.addView(cardM4a); rowFmt.addView(cardWav)
        root.addView(rowFmt)

        // trim card
        val trimCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = panelBg()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        trimCard.addView(TextView(this).apply { text = "✂️"; textSize = 24f })
        val trimTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12); rightMargin = dp(12)
            }
        }
        trimTexts.addView(TextView(this).apply {
            text = "Автообрезка тишины"; textSize = 15f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        })
        trimTexts.addView(TextView(this).apply {
            text = "Убирает тишину в начале и конце"; textSize = 12f
            setTextColor(Color.parseColor("#8A90A6"))
        })
        trimCard.addView(trimTexts)
        trimSwitch = Switch(this).apply {
            isChecked = trimOn
            setOnCheckedChangeListener { _, v ->
                trimOn = v
                prefs.edit().putBoolean("trim", v).apply()
            }
        }
        trimCard.addView(trimSwitch)
        root.addView(trimCard)

        // record button
        btnRecord = TextView(this).apply {
            text = "▶  НАЧАТЬ ЗАПИСЬ"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = btnBg("idle")
            setPadding(dp(16), dp(18), dp(16), dp(18))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(24) }
            isClickable = true; isFocusable = true
            setOnClickListener { toggle() }
        }
        root.addView(btnRecord)

        btnSub = TextView(this).apply {
            text = "Файлы сохраняются в Downloads"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8A90A6"))
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(btnSub)

        setContentView(scroll)
        askPermissions()
        updateFormatCards()
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, receiver,
            IntentFilter(RecordService.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshUi()
    }

    override fun onStop() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        stopTimer()
        super.onStop()
    }

    // ---------- logic ----------
    private fun selectFormat(f: String) {
        if (RecordService.isRunning) return
        fmt = f
        prefs.edit().putString("fmt", f).apply()
        updateFormatCards()
    }

    private fun updateFormatCards() {
        val m4aSel = fmt == "m4a"
        cardM4a.background = cardBg(m4aSel)
        cardWav.background = cardBg(!m4aSel)
        titleM4a.setTextColor(Color.parseColor(if (m4aSel) "#FFFFFF" else "#8A90A6"))
        titleWav.setTextColor(Color.parseColor(if (!m4aSel) "#FFFFFF" else "#8A90A6"))
        val en = !RecordService.isRunning
        cardM4a.isClickable = en; cardWav.isClickable = en
        cardM4a.alpha = if (en) 1f else 0.6f
        cardWav.alpha = if (en) 1f else 0.6f
    }

    private fun toggle() {
        if (RecordService.isProcessing) return
        if (!RecordService.isRunning) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            launcher.launch(mpm.createScreenCaptureIntent())
        } else {
            startService(Intent(this, RecordService::class.java).apply {
                action = RecordService.ACTION_STOP
            })
            Toast.makeText(this, "Останавливаю... идёт обрезка и сохранение", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshUi() {
        updateFormatCards()
        trimSwitch.isEnabled = !RecordService.isRunning
        if (RecordService.isRunning) {
            if (RecordService.isProcessing) {
                dotView.text = "● "
                dotView.setTextColor(Color.parseColor("#FFD54F"))
                statusTitle.text = "Обработка..."
                statusSub.text = "✂️ Обрезка тишины и сохранение...\nНе закрывайте приложение"
                btnRecord.text = "⏳ ОБРАБОТКА..."
                btnRecord.background = btnBg("proc")
                btnRecord.isClickable = false
                btnRecord.alpha = 0.7f
                stopTimer()
            } else {
                val f = (prefs.getString("fmt", "m4a") ?: "m4a").uppercase()
                val t = if (prefs.getBoolean("trim", true)) " + ✂️" else ""
                dotView.text = "● "
                dotView.setTextColor(Color.parseColor("#FF5252"))
                statusTitle.text = "ИДЁТ ЗАПИСЬ ($f$t)"
                statusSub.text = "Сверните и включите музыку в Chrome"
                btnRecord.text = "⏹  ОСТАНОВИТЬ И СОХРАНИТЬ"
                btnRecord.background = btnBg("rec")
                btnRecord.isClickable = true
                btnRecord.alpha = 1f
                startTimer()
            }
        } else {
            dotView.text = "● "
            dotView.setTextColor(Color.parseColor("#00E676"))
            statusTitle.text = "Готов к записи"
            statusSub.text = "Выберите формат и нажмите запись"
            timerView.text = "00:00"
            btnRecord.text = "▶  НАЧАТЬ ЗАПИСЬ"
            btnRecord.background = btnBg("idle")
            btnRecord.isClickable = true
            btnRecord.alpha = 1f
            stopTimer()
        }
    }

    private fun startTimer() {
        stopTimer()
        timerRunnable = object : Runnable {
            override fun run() {
                val start = prefs.getLong("start_ts", System.currentTimeMillis())
                var e = (System.currentTimeMillis() - start) / 1000
                if (e < 0) e = 0
                timerView.text = formatTime(e)
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(timerRunnable!!)
    }

    private fun stopTimer() {
        timerRunnable?.let { handler.removeCallbacks(it) }
        timerRunnable = null
    }

    private fun askPermissions() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        val need = list.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }
}
