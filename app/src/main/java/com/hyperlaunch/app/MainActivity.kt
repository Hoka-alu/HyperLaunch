package com.hyperlaunch.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var tvShizukuState: TextView
    private lateinit var tvShizukuHelp: TextView
    private lateinit var btnAdbPair: Button
    private lateinit var btnOneClickStart: Button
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
    private var rescueDialogShown = false
    private val isScanning = AtomicBoolean(false)

    private val shizukuListener: () -> Unit = {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            updateShizukuUi()
            if (ShizukuBridge.isReady()) {
                checkScaledDisplaySafety()
                runScan()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvShizukuState = findViewById(R.id.tvShizukuState)
        tvShizukuHelp = findViewById(R.id.tvShizukuHelp)
        btnAdbPair = findViewById(R.id.btnAdbPair)
        btnOneClickStart = findViewById(R.id.btnOneClickStart)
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

        btnAdbPair.setOnClickListener { startBuiltInPairingFlow() }
        btnOneClickStart.setOnClickListener { startOneClickReconnect(null) }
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
                Toast.makeText(applicationContext, "Wait for scan to finish", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val full = "$latestReport\n\n--- LAST ACTION ---\n$lastActionLog"
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("HyperLaunch Phase 4.5 Report", full))
            Toast.makeText(applicationContext, "Phase 4.5 report copied!", Toast.LENGTH_SHORT).show()
        }

        ShizukuBridge.init(shizukuListener)
        loadAppList()
        updateShizukuUi()
    }

    override fun onResume() {
        super.onResume()
        updateShizukuUi()
        if (ShizukuBridge.isReady()) {
            checkScaledDisplaySafety()
        }
    }

    override fun onDestroy() {
        ShizukuBridge.removeListener(shizukuListener)
        super.onDestroy()
    }

    private fun checkScaledDisplaySafety() {
        if (rescueDialogShown) return
        Thread {
            val scaled = QuarantineStore.isDisplayScaled(applicationContext) || TurboOptimizer.isWmSizeOverridden()
            if (scaled) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && !rescueDialogShown) {
                        rescueDialogShown = true
                        AlertDialog.Builder(this)
                            .setTitle("Scaled Display Detected")
                            .setMessage("Your screen resolution is still scaled from an active or interrupted session. Restore native 720p & session apps now?")
                            .setPositiveButton("Restore 720p") { _, _ ->
                                rescueDialogShown = false
                                runEngineAction {
                                    stopService(Intent(applicationContext, SessionWatchdogService::class.java))
                                    val d = TurboOptimizer.resetDisplayAndCompositor(applicationContext)
                                    val q = QuarantineEngine.restoreSessionApps(applicationContext)
                                    QuarantineReport(true, "Restored Native 720p", "${d.details}\n${q.title}")
                                }
                            }
                            .setNegativeButton("Keep Active") { _, _ -> rescueDialogShown = false }
                            .show()
                    }
                }
            }
        }.start()
    }

    private fun startBuiltInPairingFlow() {
        if (!ShizukuBridge.isShizukuInstalled(this)) {
            Toast.makeText(applicationContext, "Install Shizuku APK first", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/RikkaApps/Shizuku/releases")))
            return
        }
        AdbPairReceiver.showPairingNotification(this)
        Toast.makeText(
            applicationContext,
            "Notification ready! Turn on Wireless debugging -> Pair with code -> pull down notification!",
            Toast.LENGTH_LONG
        ).show()
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun startOneClickReconnect(manualPort: Int?) {
        if (!LocalAdbManager.hasSavedKeys(this)) {
            Toast.makeText(applicationContext, "Pair once first using 'Pair & Start'!", Toast.LENGTH_LONG).show()
            return
        }
        tvActionResult.text = "Enabling Wireless Debugging & starting Shizuku..."
        Thread {
            try {
                try {
                    Settings.Global.putInt(contentResolver, "adb_wifi_enabled", 1)
                    Thread.sleep(1500)
                } catch (_: Throwable) {
                }
                val mgr = LocalAdbManager.getInstance(applicationContext)
                val out = mgr.oneClickStartShizuku(applicationContext, manualPort)
                ShizukuBridge.awaitReady(2500L)
                runOnUiThread {
                    Toast.makeText(applicationContext, "Shizuku Started!", Toast.LENGTH_SHORT).show()
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    lastActionLog = "1-Click Shizuku Started!\n$out"
                    tvActionResult.text = lastActionLog
                    updateShizukuUi()
                    runScan()
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    val err = "${t.javaClass.simpleName}: ${t.message}"
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    lastActionLog = "Auto-connect failed: $err"
                    tvActionResult.text = lastActionLog
                    if (manualPort == null) {
                        promptForDevicePortOnly()
                    } else {
                        Toast.makeText(applicationContext, "Failed on port $manualPort: $err", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun promptForDevicePortOnly() {
        val input = EditText(this).apply {
            hint = "5-digit port (e.g. 41234)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("Enter Wireless Debugging Port")
            .setMessage("Your key is already saved (no pairing code needed!). Ensure Wi-Fi + Wireless debugging are ON, then type the 5-digit port shown under IP address & Port:")
            .setView(input)
            .setPositiveButton("Start Shizuku") { _, _ ->
                val p = input.text.toString().trim().toIntOrNull()
                if (p != null && p > 0) {
                    startOneClickReconnect(p)
                } else {
                    Toast.makeText(applicationContext, "Invalid port", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Open Dev Options") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } catch (_: Throwable) {
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setupScaleSpinner() {
        val presets = ScalePreset.entries
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, presets)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spScalePreset.adapter = adapter
        spScalePreset.setSelection(2)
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
            Toast.makeText(applicationContext, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        tvActionResult.text = "Compiling $pkg ($mode)... please wait 20-60s..."
        Toast.makeText(applicationContext, "Compiling $pkg to native code (up to 60s)...", Toast.LENGTH_LONG).show()
        Thread {
            val res = TurboOptimizer.compileApp(pkg, mode)
            runOnUiThread {
                Toast.makeText(applicationContext, res.title, Toast.LENGTH_LONG).show()
                if (isFinishing || isDestroyed) return@runOnUiThread
                lastActionLog = "${res.title}\n${res.details}"
                tvActionResult.text = lastActionLog
                runScan()
            }
        }.start()
    }

    private fun hyperLaunchTarget() {
        val target = selectedPkg
        if (target.isNullOrBlank()) {
            Toast.makeText(applicationContext, "Pick a target app first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(applicationContext, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        val deepSuspend = cbDeepSuspend.isChecked
        val autoRestore = cbAutoRestore.isChecked
        val scale = selectedScale
        rescueDialogShown = false
        tvActionResult.text = "Preparing HyperLaunch for $target (${scale.label})..."

        Thread {
            QuarantineEngine.grantSelfPermissions(applicationContext)
            val qRes = QuarantineEngine.runPreLaunchQuarantine(applicationContext, target, deepSuspend)
            val scaleDesc = TurboOptimizer.applyDisplayAndCompositorBoost(applicationContext, scale)
            TurboOptimizer.resetGfxStats(target)
            QuarantineStore.setActiveTargetPkg(applicationContext, target)

            val launchIntent = packageManager.getLaunchIntentForPackage(target)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    lastActionLog = "${qRes.title}\nDisplay: $scaleDesc\n${qRes.details}"
                    tvActionResult.text = lastActionLog
                }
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
                    Toast.makeText(applicationContext, "Cannot launch $target", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun readTargetBenchmark() {
        val target = selectedPkg ?: return
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(applicationContext, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        tvActionResult.text = "Reading gfxinfo framestats for $target..."
        Thread {
            val bench = TurboOptimizer.readGfxBenchmark(target)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                lastActionLog = bench
                tvActionResult.text = bench
            }
        }.start()
    }

    private fun runEngineAction(block: () -> QuarantineReport) {
        if (!ShizukuBridge.isReady()) {
            Toast.makeText(applicationContext, "Connect Shizuku first!", Toast.LENGTH_SHORT).show()
            return
        }
        tvActionResult.text = "Running privileged operation..."
        Thread {
            val res = block()
            runOnUiThread {
                Toast.makeText(applicationContext, res.title, Toast.LENGTH_LONG).show()
                if (isFinishing || isDestroyed) return@runOnUiThread
                lastActionLog = "${res.title}\n${res.details}"
                tvActionResult.text = lastActionLog
                runScan()
            }
        }.start()
    }

    private fun loadAppList() {
        Thread {
            val loaded = DeviceForensics.scanLaunchableApps(applicationContext)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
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
                tvShizukuHelp.text = "Install Shizuku APK, then tap Pair & Start above."
                btnShizukuAction.text = "Get Shizuku"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.NOT_RUNNING -> {
                tvShizukuState.text = "Shizuku: Not Running"
                tvShizukuState.setTextColor(Color.parseColor("#D29922"))
                tvShizukuHelp.text = if (LocalAdbManager.hasSavedKeys(this)) {
                    "Connect Wi-Fi -> tap '1-Click Start' (or 'Pair & Start' if needed)."
                } else {
                    "Connect Wi-Fi -> tap 'Pair & Start' to pair & launch Shizuku directly!"
                }
                btnShizukuAction.text = "Open Shizuku"
                btnUnlockOverlay.isEnabled = false
            }
            ShizukuStatus.PERMISSION_REQUIRED -> {
                tvShizukuState.text = "Shizuku: Needs Permission"
                tvShizukuState.setTextColor(Color.parseColor("#58A6FF"))
                tvShizukuHelp.text = "Tap Connect Shizuku to grant access."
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
                tvShizukuHelp.text = "Built-in ADB & Phase 4.5 Turbo Engine ready."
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
                    applicationContext,
                    if (allowed) "Overlay + UsageStats + SecureSettings UNLOCKED!" else "Granted; check overlay",
                    Toast.LENGTH_SHORT
                ).show()
                if (!isFinishing && !isDestroyed) runScan()
            }
        }.start()
    }

    private fun runScan() {
        if (!isScanning.compareAndSet(false, true)) return
        tvHealthBadge.text = "Running Phase 4.5 Audit..."
        tvHealthBadge.setTextColor(Color.parseColor("#58A6FF"))

        val pkg = selectedPkg
        Thread {
            try {
                val result = DeviceForensics.collect(applicationContext, pkg)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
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
            } finally {
                isScanning.set(false)
            }
        }.start()
    }
}
