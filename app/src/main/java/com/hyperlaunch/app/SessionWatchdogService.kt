package com.hyperlaunch.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

class SessionWatchdogService : Service() {

    companion object {
        private const val CHANNEL_ID = "hyperlaunch_session"
        private const val NOTIF_ID = 2001
        const val ACTION_RESTORE_NOW = "com.hyperlaunch.app.RESTORE_NOW"
        const val ACTION_ADB_PAIR = "com.hyperlaunch.app.ACTION_ADB_PAIR"
        const val EXTRA_TARGET_PKG = "target_pkg"
        const val EXTRA_SCALE_LABEL = "scale_label"
        const val EXTRA_AUTO_RESTORE = "auto_restore"
        private const val EXTRA_DEV_PORT = "dev_port"
        private const val EXTRA_PAIR_PORT = "pair_port"
        private const val EXTRA_PAIR_CODE = "pair_code"

        fun startSession(
            context: Context,
            targetPkg: String,
            scaleLabel: String,
            autoRestore: Boolean
        ) {
            val i = Intent(context, SessionWatchdogService::class.java).apply {
                putExtra(EXTRA_TARGET_PKG, targetPkg)
                putExtra(EXTRA_SCALE_LABEL, scaleLabel)
                putExtra(EXTRA_AUTO_RESTORE, autoRestore)
            }
            context.startForegroundService(i)
        }

        fun startAdbPair(
            context: Context,
            devPort: Int,
            pairPort: Int,
            code: String
        ) {
            val i = Intent(context, SessionWatchdogService::class.java).apply {
                action = ACTION_ADB_PAIR
                putExtra(EXTRA_DEV_PORT, devPort)
                putExtra(EXTRA_PAIR_PORT, pairPort)
                putExtra(EXTRA_PAIR_CODE, code)
            }
            context.startForegroundService(i)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var pillView: View? = null
    private var targetPkg: String? = null
    private var scaleLabel: String = "Active"
    private var autoRestore: Boolean = true
    private var hasActiveSession: Boolean = false
    private var sawTargetForeground = false
    private var lastKnownFg: String? = null
    private var awayTicks = 0
    private var restoring = false

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (restoring || !hasActiveSession) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) {
                handler.postDelayed(this, 5000L)
                return
            }

            if (autoRestore && !targetPkg.isNullOrBlank() && hasUsageStatsPermission()) {
                val polled = queryCurrentForegroundApp()
                if (polled != null) {
                    lastKnownFg = polled
                }
                val fg = lastKnownFg
                if (fg == targetPkg) {
                    sawTargetForeground = true
                    awayTicks = 0
                } else if (sawTargetForeground && fg != null && !isSafeOverlayHelper(fg)) {
                    val isHomeOrSelf = fg.contains("launcher", ignoreCase = true) || fg == packageName
                    awayTicks += if (isHomeOrSelf) 3 else 1
                    if (awayTicks >= 6) {
                        performFullRestore("Exited $targetPkg -> Auto-Restored!")
                        return
                    }
                }
            }
            updatePillTextFast()
            handler.postDelayed(this, 2500L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()

        if (intent?.action == ACTION_ADB_PAIR) {
            startForeground(NOTIF_ID, buildNotification("Pairing Wireless ADB..."))
            val devPort = intent.getIntExtra(EXTRA_DEV_PORT, -1).takeIf { it > 0 }
            val pairPort = intent.getIntExtra(EXTRA_PAIR_PORT, -1)
            val code = intent.getStringExtra(EXTRA_PAIR_CODE).orEmpty()
            runAdbPairingJob(devPort, pairPort, code)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_RESTORE_NOW) {
            startForeground(NOTIF_ID, buildNotification("Restoring display & apps..."))
            performFullRestore("Session & Display Restored!")
            return START_NOT_STICKY
        }

        val isSystemRestart = (intent == null)
        targetPkg = intent?.getStringExtra(EXTRA_TARGET_PKG) ?: QuarantineStore.getActiveTargetPkg(this)
        scaleLabel = intent?.getStringExtra(EXTRA_SCALE_LABEL) ?: "Turbo"
        autoRestore = intent?.getBooleanExtra(EXTRA_AUTO_RESTORE, true) ?: true
        hasActiveSession = true
        sawTargetForeground = isSystemRestart && QuarantineStore.isDisplayScaled(this)
        lastKnownFg = null
        awayTicks = 0
        restoring = false

        startForeground(NOTIF_ID, buildNotification("Active: ${targetPkg ?: "Session"} ($scaleLabel)"))

        if (Settings.canDrawOverlays(this)) {
            showFloatingPill()
        }

        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, 3000L)
        return START_STICKY
    }

    override fun onDestroy() {
        hasActiveSession = false
        handler.removeCallbacks(watchdogRunnable)
        removeFloatingPill()
        super.onDestroy()
    }

    private fun runAdbPairingJob(devPort: Int?, pairPort: Int, code: String) {
        val appCtx = applicationContext
        Thread {
            try {
                val mgr = LocalAdbManager.getInstance(appCtx)
                val out = mgr.pairAndStartShizuku(appCtx, devPort, pairPort, code)
                ShizukuBridge.awaitReady(2000L)
                handler.post {
                    Toast.makeText(appCtx, "Shizuku Started! Tap notification.", Toast.LENGTH_LONG).show()
                }
                AdbPairReceiver.updateStatusNotification(
                    appCtx,
                    "Shizuku Started!",
                    "Tap here to return to HyperLaunch. Output: ${out.take(120).ifBlank { "OK" }}"
                )
            } catch (t: Throwable) {
                val err = "${t.javaClass.simpleName}: ${t.message}"
                handler.post {
                    Toast.makeText(appCtx, "ADB Pair Status: $err", Toast.LENGTH_LONG).show()
                }
                AdbPairReceiver.updateStatusNotification(
                    appCtx,
                    "ADB Pair Status (Tap to Open HyperLaunch)",
                    err
                )
            } finally {
                handler.post {
                    if (!hasActiveSession) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }.start()
    }

    private fun performFullRestore(toastMsg: String) {
        if (restoring) return
        restoring = true
        hasActiveSession = false
        handler.removeCallbacks(watchdogRunnable)
        Thread {
            var restored = false
            if (ShizukuBridge.awaitReady(2500L)) {
                TurboOptimizer.resetDisplayAndCompositor(applicationContext)
                QuarantineEngine.restoreSessionApps(applicationContext)
                restored = true
            } else {
                try {
                    val mgr = LocalAdbManager.getInstance(applicationContext)
                    if (mgr.tryEmergencyDisplayReset(applicationContext)) {
                        QuarantineStore.setDisplayScaled(applicationContext, false)
                        QuarantineStore.setActiveTargetPkg(applicationContext, null)
                        restored = true
                    }
                } catch (_: Throwable) {
                }
            }
            handler.post {
                val msg = if (restored) toastMsg else "Open HyperLaunch to tap Reset Display!"
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                removeFloatingPill()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingPill() {
        if (pillView != null) return
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#CC0D1117"))
            setPadding(20, 10, 20, 10)
        }

        val tvStatus = TextView(this).apply {
            tag = "status"
            text = "HL $scaleLabel"
            setTextColor(Color.parseColor("#58A6FF"))
            textSize = 11f
        }

        val tvReset = TextView(this).apply {
            text = "  [RESET]"
            setTextColor(Color.parseColor("#FFA198"))
            textSize = 11f
            setOnClickListener { performFullRestore("Manual Pill Reset Done!") }
        }

        container.addView(tvStatus)
        container.addView(tvReset)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 140
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        container.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (touchX - ev.rawX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 4 || abs(dy) > 4) {
                        params.x = startX + dx
                        params.y = startY + dy
                        try {
                            wm?.updateViewLayout(container, params)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm?.addView(container, params)
            pillView = container
        } catch (_: Throwable) {
        }
    }

    private fun updatePillTextFast() {
        val pill = pillView ?: return
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val freeMb = (mi.availMem / (1024L * 1024L)).toInt()
        val tv = pill.findViewWithTag<TextView>("status") ?: return
        tv.text = "HL $scaleLabel • ${freeMb}MB"
    }

    private fun removeFloatingPill() {
        val v = pillView ?: return
        try {
            wm?.removeView(v)
        } catch (_: Throwable) {
        }
        pillView = null
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun queryCurrentForegroundApp(): String? {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 30_000L, now)
            val ev = UsageEvents.Event()
            var lastPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                if (ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    lastPkg = ev.packageName
                }
            }
            lastPkg
        } catch (_: Throwable) {
            null
        }
    }

    private fun isSafeOverlayHelper(pkg: String): Boolean {
        return pkg == packageName ||
            pkg == "com.android.systemui" ||
            pkg.contains("inputmethod") ||
            pkg.contains("permissioncontroller")
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "HyperLaunch Session", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val restoreIntent = Intent(this, SessionWatchdogService::class.java).apply {
            action = ACTION_RESTORE_NOW
        }
        val restorePi = PendingIntent.getService(
            this,
            1,
            restoreIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val actionIcon = Icon.createWithResource(this, R.drawable.ic_launcher)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("HyperLaunch Turbo Active")
            .setContentText(text)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(actionIcon, "RESTORE DISPLAY & APPS", restorePi).build())
            .setOngoing(true)
            .build()
    }
}
