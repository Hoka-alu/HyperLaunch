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
    private lateinit var spScalePreset: Spinner
    private lateinit var cbAutoRestore: CheckBox
    private lateinit var cbDeepSuspend: CheckBox
    private lateinit var tvHealthBadge: TextView
    private lateinit var tvHealthDetail: TextView
    private lateinit var tvActionResult: TextView
    private lateinit var tvReport: TextView

    private var appList: List<AppEntry> = emptyList()
    private var selectedPkg: String? = null
    private var selectedScale: ScalePreset = ScalePreset.TURBO_75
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
        spScalePreset = findViewById(R.id.spScalePreset)
        cbAutoRestore = findViewById(R.id.cbAutoRestore)
        cbDeepSuspend = findViewById(R.id.cbDeepSuspend)
        tvHealthBadge = findViewById(R.id.tvHealthBadge)
        tvHealthDetail = findViewById(R.id.tvHealthDetail)
        tvActionResult = findViewById(R.id.tvActionResult)
        tvReport = findViewById(R.id.tvReport)

        setupScaleSpinner()

        btnShizukuAction.setOnClickListener { handleShizukuButton() }
        btnUnlockOverlay.setOnClickListener { unlockOverlayAndStats() }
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

        findViewById<Button>(R.id.btnCompileSpeed).setOnClickListener {
            compileTarget("speed")
        }
        findViewById<Button>(R.id.btnCompileProfile).setOnClickListener {
            compileTarget("speed-profile")
        }

        findViewById<Button>(R.id.btnTurboLaunch).setOnClickListener {
            hyperLaunchTarget()
        }
        findViewById<Button>(R.id.btnRestoreSession).setOnClickListener {
            runEngineAction {
                stopService(Intent(applicationContext, SessionWatchdogService::class.java))
                val d = TurboOptimizer.resetDisplayAndCompositor(applicationContext)
                val q = QuarantineEngine.restoreSessionApps(applicationContext)
                QuarantineReport(true, "Display & Session Reset", "${d.details}\n${q.title}")
            }
        }
        findViewById<Button>(R.id.btnBenchmark).setOnClickListener {
            readTargetBenchmark()
        }

        findViewById<Button>(R.id.btnRefresh).setOnClickListener { runScan() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            if (latestReport.isBlank()) {
                Toast.makeText(this, "Wait for scan to finish", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val full = "$latestReport\n\n--- LAST ACTION ---\n$lastActionLog"
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("HyperLaunch Phase 4 Report", full))
            Toast.makeText(this, "Phase 4 report copied!", Toast.LENGTH_SHORT).show()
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

    private fun setupScaleSpinner() {
        val presets = ScalePreset.entries
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, presets)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spScalePreset.adapter = adapter
        spScalePreset.setSelection(2) // Default: 0.75x Turbo
        spScalePreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                selectedScale = presets[pos]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun compileTarget(mode: String) {
        val pkg = selectedPkg ?: return
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(this, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        tvActionResult.text = "Compiling $pkg ($mode)... please wait 10-25s..."
        Toast.makeText(this, "Compiling $pkg to native code...", Toast.LENGTH_SHORT).show()
        Thread {
            val res = TurboOptimizer.compileApp(pkg, mode)
            runOnUiThread {
                lastActionLog = "${res.title}\n${res.details}"
                tvActionResult.text = lastActionLog
                Toast.makeText(this, res.title, Toast.LENGTH_LONG).show()
                runScan()
            }
        }.start()
    }

    private fun hyperLaunchTarget() {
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
        val autoRestore = cbAutoRestore.isChecked
        val scale = selectedScale
        tvActionResult.text = "Preparing HyperLaunch for $target (${scale.label})..."

        Thread {
            QuarantineEngine.grantSelfPermissions(applicationContext)
            val qRes = QuarantineEngine.runPreLaunchQuarantine(applicationContext, target, deepSuspend)
            val scaleDesc = TurboOptimizer.applyDisplayAndCompositorBoost(applicationContext, scale)
            TurboOptimizer.resetGfxStats(target)
            QuarantineStore.setActiveTargetPkg(applicationContext, target)

            val launchIntent = packageManager.getLaunchIntentForPackage(target)
            runOnUiThread {
                lastActionLog = "${qRes.title}\nDisplay: $scaleDesc\n${qRes.details}"
                tvActionResult.text = lastActionLog
                if (launchIntent != null) {
                    SessionWatchdogService.startSession(
                        applicationContext,
                        target,
                        "${(scale.factor * 100).toInt()}%",
                        autoRestore
                    )
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                } else {
                    Toast.makeText(this, "Cannot launch $target", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun readTargetBenchmark() {
        val target = selectedPkg ?: return
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(this, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        tvActionResult.text = "Reading gfxinfo framestats for $target..."
        Thread {
            val bench = TurboOptimizer.readGfxBenchmark(target)
            runOnUiThread {
                lastActionLog = bench
                tvActionResult.text = bench
            }
        }.start()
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
                tvShizukuHelp.text = "Tap button below to download Shizuku."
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
                tvShizukuHelp.text = "Phase 4 Turbo Engine unlocked."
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

    private fun unlockOverlayAndStats() {
        if (!ShizukuBridge.isReady()) return
        Thread {
            QuarantineEngine.grantSelfPermissions(applicationContext)
            val allowed = Settings.canDrawOverlays(applicationContext)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (allowed) "Overlay + UsageStats UNLOCKED!" else "Granted UsageStats; check overlay",
                    Toast.LENGTH_SHORT
                ).show()
                runScan()
            }
        }.start()
    }

    private fun runScan() {
        tvHealthBadge.text = "Running Phase 4 Audit..."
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
