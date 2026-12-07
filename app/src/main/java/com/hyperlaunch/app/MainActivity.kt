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
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvShizukuState: TextView
    private lateinit var tvShizukuHelp: TextView
    private lateinit var btnShizukuAction: Button
    private lateinit var btnUnlockOverlay: Button
    private lateinit var cardMemFusion: LinearLayout
    private lateinit var tvMemFusionWarn: TextView
    private lateinit var spTargetApp: Spinner
    private lateinit var cbDeepSuspend: CheckBox
    private lateinit var tvHealthBadge: TextView
    private lateinit var tvHealthDetail: TextView
    private lateinit var tvActionResult: TextView
    private lateinit var tvReport: TextView

    private var appList: List<AppEntry> = emptyList()
    private var selectedPkg: String? = null
    private var latestReport: String = ""
    private var lastActionLog: String = "none yet"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvShizukuState = findViewById(R.id.tvShizukuState)
        tvShizukuHelp = findViewById(R.id.tvShizukuHelp)
        btnShizukuAction = findViewById(R.id.btnShizukuAction)
        btnUnlockOverlay = findViewById(R.id.btnUnlockOverlay)
        cardMemFusion = findViewById(R.id.cardMemFusion)
        tvMemFusionWarn = findViewById(R.id.tvMemFusionWarn)
        spTargetApp = findViewById(R.id.spTargetApp)
        cbDeepSuspend = findViewById(R.id.cbDeepSuspend)
        tvHealthBadge = findViewById(R.id.tvHealthBadge)
        tvHealthDetail = findViewById(R.id.tvHealthDetail)
        tvActionResult = findViewById(R.id.tvActionResult)
        tvReport = findViewById(R.id.tvReport)

        btnShizukuAction.setOnClickListener { handleShizukuButton() }
        btnUnlockOverlay.setOnClickListener { unlockAndroidGoOverlay() }
        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }

        findViewById<Button>(R.id.btnSystemTune).setOnClickListener {
            runEngineAction { QuarantineEngine.applySystemZeroSwapTune(applicationContext) }
        }
        findViewById<Button>(R.id.btnRevertTune).setOnClickListener {
            runEngineAction { QuarantineEngine.revertSystemZeroSwapTune(applicationContext) }
        }
        findViewById<Button>(R.id.btnQuarantineBloat).setOnClickListener {
            runEngineAction { QuarantineEngine.quarantineHiOsBloat(applicationContext) }
        }
        findViewById<Button>(R.id.btnRestoreBloat).setOnClickListener {
            runEngineAction { QuarantineEngine.restoreHiOsBloat(applicationContext) }
        }
        findViewById<Button>(R.id.btnTurboLaunch).setOnClickListener {
            launchWithQuarantine()
        }
        findViewById<Button>(R.id.btnRestoreSession).setOnClickListener {
            runEngineAction { QuarantineEngine.restoreSessionApps(applicationContext) }
        }

        findViewById<Button>(R.id.btnRefresh).setOnClickListener { runScan() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            if (latestReport.isBlank()) {
                Toast.makeText(this, "Wait for scan to finish", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val full = "$latestReport\n\n--- LAST QUARANTINE ACTION ---\n$lastActionLog"
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("HyperLaunch Phase 3 Report", full))
            Toast.makeText(this, "Phase 3 report copied!", Toast.LENGTH_SHORT).show()
        }

        ShizukuBridge.init {
            runOnUiThread {
                updateShizukuUi()
                if (ShizukuBridge.isReady()) runScan()
            }
        }

        loadAppList()
        updateShizukuUi()
        runScan()
    }

    override fun onResume() {
        super.onResume()
        updateShizukuUi()
        runScan()
    }

    override fun onDestroy() {
        ShizukuBridge.release()
        super.onDestroy()
    }

    private fun runEngineAction(block: () -> QuarantineReport) {
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(this, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        tvActionResult.text = "Running privileged operation..."
        Thread {
            val res = block()
            runOnUiThread {
                lastActionLog = "${res.title}\n${res.details}"
                tvActionResult.text = lastActionLog
                Toast.makeText(this, res.title, Toast.LENGTH_LONG).show()
                runScan()
            }
        }.start()
    }

    private fun launchWithQuarantine() {
        val target = selectedPkg
        if (target.isNullOrBlank()) {
            Toast.makeText(this, "Pick a target app first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(this, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        val deepSuspend = cbDeepSuspend.isChecked
        tvActionResult.text = "Quarantining RAM hogs before launching $target..."

        Thread {
            val res = QuarantineEngine.runPreLaunchQuarantine(applicationContext, target, deepSuspend)
            val launchIntent = packageManager.getLaunchIntentForPackage(target)
            runOnUiThread {
                lastActionLog = "${res.title}\n${res.details}"
                tvActionResult.text = lastActionLog
                Toast.makeText(this, res.title, Toast.LENGTH_LONG).show()
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                } else {
                    Toast.makeText(this, "Cannot launch $target", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun loadAppList() {
        Thread {
            val loaded = DeviceForensics.scanLaunchableApps(applicationContext)
            runOnUiThread {
                appList = loaded
                val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, loaded)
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
                tvShizukuHelp.text = "Tap button below to download official Shizuku."
                btnShizukuAction.text = "Get Shizuku"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.NOT_RUNNING -> {
                tvShizukuState.text = "Shizuku: Not Running"
                tvShizukuState.setTextColor(Color.parseColor("#D29922"))
                tvShizukuHelp.text = "Start Shizuku via Termux (bash ~/sz.sh) or Wireless Debugging."
                btnShizukuAction.text = "Open Shizuku"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.PERMISSION_REQUIRED -> {
                tvShizukuState.text = "Shizuku: Needs Permission"
                tvShizukuState.setTextColor(Color.parseColor("#58A6FF"))
                tvShizukuHelp.text = "Tap Grant Access to enable UID 2000 engine."
                btnShizukuAction.text = "Grant Access"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.CONNECTING -> {
                tvShizukuState.text = "Shizuku: Connecting..."
                tvShizukuState.setTextColor(Color.parseColor("#58A6FF"))
                tvShizukuHelp.text = "Binding privileged AIDL UserService..."
                btnShizukuAction.text = "Reconnect"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.READY -> {
                tvShizukuState.text = "Shizuku: CONNECTED (UID ${ShizukuBridge.getUid()})"
                tvShizukuState.setTextColor(Color.parseColor("#3FB950"))
                tvShizukuHelp.text = "Zero-Swap Engine & Bloat Quarantine unlocked."
                btnShizukuAction.text = "Rebind"
                btnUnlockOverlay.isEnabled = true
            }
        }
    }

    private fun handleShizukuButton() {
        when (ShizukuBridge.getStatus(this)) {
            ShizukuStatus.NOT_INSTALLED -> {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/RikkaApps/Shizuku/releases")))
            }
            ShizukuStatus.NOT_RUNNING -> {
                packageManager.getLaunchIntentForPackage(ShizukuBridge.SHIZUKU_PKG)?.let { startActivity(it) }
            }
            ShizukuStatus.PERMISSION_REQUIRED -> ShizukuBridge.requestPermission()
            ShizukuStatus.CONNECTING, ShizukuStatus.READY -> {
                ShizukuBridge.ensureServiceBound()
                updateShizukuUi()
                runScan()
            }
        }
    }

    private fun unlockAndroidGoOverlay() {
        if (!ShizukuBridge.isReady()) return
        Thread {
            val out = ShizukuBridge.runCommand("appops set $packageName SYSTEM_ALERT_WINDOW allow")
            val allowed = Settings.canDrawOverlays(applicationContext)
            runOnUiThread {
                Toast.makeText(this, if (allowed) "Go Overlay UNLOCKED!" else "Result: $out", Toast.LENGTH_SHORT).show()
                runScan()
            }
        }.start()
    }

    private fun runScan() {
        tvHealthBadge.text = "Running Phase 3 Audit..."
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

                if (result.memFusionActive) {
                    cardMemFusion.visibility = View.VISIBLE
                    tvMemFusionWarn.text = "MemFusion Active (${result.memFusionMb} MB eMMC Swapfile!)"
                } else {
                    cardMemFusion.visibility = View.GONE
                }
            }
        }.start()
    }
}
