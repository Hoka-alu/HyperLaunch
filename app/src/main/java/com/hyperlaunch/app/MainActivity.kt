package com.hyperlaunch.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvHealthBadge: TextView
    private lateinit var tvHealthDetail: TextView
    private lateinit var tvReport: TextView
    private var latestReport: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvHealthBadge = findViewById(R.id.tvHealthBadge)
        tvHealthDetail = findViewById(R.id.tvHealthDetail)
        tvReport = findViewById(R.id.tvReport)

        findViewById<Button>(R.id.btnRefresh).setOnClickListener { runScan() }

        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            if (latestReport.isBlank()) {
                Toast.makeText(this, "Wait for scan to finish", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("HyperLaunch BF6 Report", latestReport))
            Toast.makeText(this, "Report copied! Paste it in chat.", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnDevSettings).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }

        runScan()
    }

    private fun runScan() {
        tvHealthBadge.text = "Scanning BF6 hardware..."
        tvHealthBadge.setTextColor(Color.parseColor("#58A6FF"))

        Thread {
            val result = DeviceForensics.collect(applicationContext)
            runOnUiThread {
                latestReport = result.fullReport
                tvHealthBadge.text = result.badge
                tvHealthBadge.setTextColor(
                    Color.parseColor(if (result.isWarning) "#F85149" else "#3FB950")
                )
                tvHealthDetail.text = result.summary
                tvReport.text = result.fullReport
            }
        }.start()
    }
}
