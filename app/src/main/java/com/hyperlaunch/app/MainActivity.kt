package com.hyperlaunch.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvShizukuState: TextView
    private lateinit var tvShizukuHelp: TextView
    private lateinit var btnShizukuAction: Button
    private lateinit var btnUnlockOverlay: Button
    private lateinit var spTargetApp: Spinner
    private lateinit var tvHealthBadge: TextView
    private lateinit var tvHealthDetail: TextView
    private lateinit var tvReport: TextView

    private var appList: List<AppEntry> = emptyList()
    private var selectedPkg: String? = null
    private var latestReport: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvShizukuState = findViewById(R.id.tvShizukuState)
        tvShizukuHelp = findViewById(R.id.tvShizukuHelp)
        btnShizukuAction = findViewById(R.id.btnShizukuAction)
        btnUnlockOverlay = findViewById(R.id.btnUnlockOverlay)
        spTargetApp = findViewById(R.id.spTargetApp)
        tvHealthBadge = findViewById(R.id.tvHealthBadge)
        tvHealthDetail = findViewById(R.id.tvHealthDetail)
        tvReport = findViewById(R.id.tvReport)

        btnShizukuAction.setOnClickListener { handleShizukuButton() }
        btnUnlockOverlay.setOnClickListener { unlockAndroidGoOverlay() }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener { runScan() }

        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            if (latestReport.isBlank()) {
                Toast.makeText(this, "Wait for scan to finish", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("HyperLaunch Phase 2 Report", latestReport))
            Toast.makeText(this, "Phase 2 report copied!", Toast.LENGTH_SHORT).show()
        }

        ShizukuBridge.init {
            runOnUiThread {
                updateShizukuUi()
                if (ShizukuBridge.isReady()) {
                    runScan()
                }
            }
        }

        loadAppList()
        updateShizukuUi()
        runScan()
    }

    override fun onResume() {
        super.onResume()
        updateShizukuUi()
    }

    override fun onDestroy() {
        ShizukuBridge.release()
        super.onDestroy()
    }

    private fun loadAppList() {
        Thread {
            val loaded = DeviceForensics.scanLaunchableApps(applicationContext)
            runOnUiThread {
                appList = loaded
                val adapter = ArrayAdapter(
                    this,
                    android.R.layout.simple_spinner_item,
                    loaded
                )
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                spTargetApp.adapter = adapter
                selectedPkg = loaded.firstOrNull()?.packageName

                spTargetApp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                        val picked = appList.getOrNull(pos)?.packageName
                        if (picked != selectedPkg) {
                            selectedPkg = picked
                            runScan()
                        }
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
                runScan()
            }
        }.start()
    }

    private fun updateShizukuUi() {
        val status = ShizukuBridge.getStatus(this)
        when (status) {
            ShizukuStatus.NOT_INSTALLED -> {
                tvShizukuState.text = "Shizuku: Not Installed"
                tvShizukuState.setTextColor(Color.parseColor("#F85149"))
                tvShizukuHelp.text = "Tap button below to download official Shizuku APK (free, no root)."
                btnShizukuAction.text = "Get Shizuku"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.NOT_RUNNING -> {
                tvShizukuState.text = "Shizuku: Installed, Not Running"
                tvShizukuState.setTextColor(Color.parseColor("#D29922"))
                tvShizukuHelp.text = "Open Shizuku -> Pair -> Start via Wireless Debugging (needs Wi-Fi on for 10s)."
                btnShizukuAction.text = "Open Shizuku"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.PERMISSION_REQUIRED -> {
                tvShizukuState.text = "Shizuku: Running (Needs Permission)"
                tvShizukuState.setTextColor(Color.parseColor("#58A6FF"))
                tvShizukuHelp.text = "Tap Grant Access so HyperLaunch can use UID 2000 optimization engine."
                btnShizukuAction.text = "Grant Access"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.CONNECTING -> {
                tvShizukuState.text = "Shizuku: Starting UID 2000 Service..."
                tvShizukuState.setTextColor(Color.parseColor("#58A6FF"))
                tvShizukuHelp.text = "Binding privileged AIDL UserService..."
                btnShizukuAction.text = "Reconnect"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.READY -> {
                tvShizukuState.text = "Shizuku: CONNECTED (UID ${ShizukuBridge.getUid()})"
                tvShizukuState.setTextColor(Color.parseColor("#3FB950"))
                tvShizukuHelp.text = "Privileged shell bridge active. Tap Deep Audit or Unlock Go Overlay."
                btnShizukuAction.text = "Rebind"
                btnUnlockOverlay.isEnabled = true
            }
        }
    }

    private fun handleShizukuButton() {
        when (ShizukuBridge.getStatus(this)) {
            ShizukuStatus.NOT_INSTALLED -> {
                val url = "https://github.com/RikkaApps/Shizuku/releases"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
            ShizukuStatus.NOT_RUNNING -> {
                val launch = packageManager.getLaunchIntentForPackage(ShizukuBridge.SHIZUKU_PKG)
                if (launch != null) startActivity(launch)
            }
            ShizukuStatus.PERMISSION_REQUIRED -> {
                ShizukuBridge.requestPermission()
            }
            ShizukuStatus.CONNECTING, ShizukuStatus.READY -> {
                ShizukuBridge.ensureServiceBound()
                updateShizukuUi()
                runScan()
            }
        }
    }

    private fun unlockAndroidGoOverlay() {
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(this, "Connect Shizuku first", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val out = ShizukuBridge.runCommand(
                "appops set ${packageName} SYSTEM_ALERT_WINDOW allow"
            )
            val allowed = Settings.canDrawOverlays(applicationContext)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (allowed) "Android Go Overlay UNLOCKED!" else "Result: $out",
                    Toast.LENGTH_LONG
                ).show()
                runScan()
            }
        }.start()
    }

    private fun runScan() {
        tvHealthBadge.text = "Running Phase 2 Audit..."
        tvHealthBadge.setTextColor(Color.parseColor("#58A6FF"))

        val pkg = selectedPkg
        Thread {
            val result = DeviceForensics.collect(applicationContext, pkg)
            runOnUiThread {
                latestReport = result.fullReport
                tvHealthBadge.text = result.badge
                tvHealthBadge.setTextColor(
                    Color.parseColor(if (result.isWarning) "#D29922" else "#3FB950")
                )
                tvHealthDetail.text = result.summary
                tvReport.text = result.fullReport
            }
        }.start()
    }
}
