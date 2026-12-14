package com.example.audiograbber

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var btn: Button
    private lateinit var radioM4a: RadioButton
    private lateinit var radioWav: RadioButton

    private val prefs by lazy { getSharedPreferences("ag", MODE_PRIVATE) }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { refreshUi() }
    }

    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val fmt = if (radioWav.isChecked) "wav" else "m4a"
            prefs.edit().putString("fmt", fmt).apply()

            ContextCompat.startForegroundService(this,
                Intent(this, RecordService::class.java).apply {
                    putExtra("RESULT_CODE", r.resultCode)
                    putExtra("DATA", r.data)
                    putExtra(RecordService.EXTRA_FORMAT, fmt)
                })
        } else {
            Toast.makeText(this, "Нет разрешения", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 96, 48, 48)
        }

        root.addView(TextView(this).apply {
            text = "AudioGrabber"
            textSize = 24f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 32)
        })

        status = TextView(this).apply {
            textSize = 16f; gravity = Gravity.CENTER; setPadding(0, 0, 0, 32)
        }
        root.addView(status)

        root.addView(TextView(this).apply {
            text = "Формат файла:"; textSize = 14f; setPadding(0, 0, 0, 8)
        })

        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        radioM4a = RadioButton(this).apply {
            text = "M4A  (~1.4 МБ/мин)"
            isChecked = prefs.getString("fmt", "m4a") == "m4a"
        }
        radioWav = RadioButton(this).apply {
            text = "WAV  (~10 МБ/мин)"
            isChecked = prefs.getString("fmt", "m4a") == "wav"
        }
        rg.addView(radioM4a); rg.addView(radioWav)
        root.addView(rg)

        root.addView(TextView(this).apply {
            text = "M4A — сжатый AAC, малый размер.\nWAV — без сжатия, студийное качество."
            textSize = 12f; setTextColor(Color.GRAY)
            gravity = Gravity.CENTER; setPadding(0, 8, 0, 32)
        })

        btn = Button(this).apply {
            setOnClickListener { toggle() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        root.addView(btn)

        setContentView(root)
        askPermissions()
        refreshUi()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, receiver,
            IntentFilter(RecordService.ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshUi()
    }

    override fun onStop() { unregisterReceiver(receiver); super.onStop() }

    private fun toggle() {
        if (!RecordService.isRunning) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            launcher.launch(mpm.createScreenCaptureIntent())
        } else {
            startService(Intent(this, RecordService::class.java).apply {
                action = RecordService.ACTION_STOP
            })
            Toast.makeText(this, "Сохранено в Downloads!", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshUi() {
        if (RecordService.isRunning) {
            val fmt = prefs.getString("fmt", "m4a")?.uppercase() ?: "M4A"
            status.text = "⏺ ИДЁТ ЗАПИСЬ ($fmt)...\nОткройте Chrome и включите музыку"
            status.setTextColor(Color.parseColor("#FF5252"))
            btn.text = "⏹  ОСТАНОВИТЬ И СОХРАНИТЬ"
            radioM4a.isEnabled = false; radioWav.isEnabled = false
        } else {
            status.text = "Готов к записи"
            status.setTextColor(Color.WHITE)
            btn.text = "▶  НАЧАТЬ ЗАПИСЬ"
            radioM4a.isEnabled = true; radioWav.isEnabled = true
        }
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
