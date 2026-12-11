package com.hyperlaunch.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.opengl.GLES20
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import kotlin.math.roundToInt

data class AppEntry(
    val label: String,
    val packageName: String,
    val isSystem: Boolean
) {
    override fun toString(): String = "$label ($packageName)"
}

data class MemSnapshot(
    val availMb: Int,
    val totalMb: Int,
    val swapUsedMb: Int,
    val swapTotalMb: Int
)

data class ForensicsResult(
    val badge: String,
    val isWarning: Boolean,
    val summary: String,
    val fullReport: String,
    val memFusionActive: Boolean,
    val memFusionMb: Int
)

object DeviceForensics {

    val TRANSSION_BLOAT = listOf(
        "com.transsion.phonemaster",
        "com.transsion.phonemanager",
        "com.transsion.magazineservice.hios",
        "com.transsion.trancare",
        "com.transsion.hamal",
        "com.transsion.tecnospot",
        "com.transsion.carlcare",
        "com.transsion.aivoiceassistant",
        "com.transsion.videocallenhancer",
        "com.transsion.zahooc",
        "com.transsnet.store",
        "net.bat.store",
        "com.talpa.hibrowser",
        "com.rlk.weathers",
        "com.facebook.appmanager",
        "com.facebook.services",
        "com.facebook.system"
    )

    fun readQuickSnapshot(context: Context): MemSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val procMem = parseProcMemInfo()
        val totalMb = (memInfo.totalMem / (1024.0 * 1024.0)).roundToInt()
        val availMb = (memInfo.availMem / (1024.0 * 1024.0)).roundToInt()
        val swapTotalMb = ((procMem["SwapTotal"] ?: 0L) / 1024.0).roundToInt()
        val swapFreeMb = ((procMem["SwapFree"] ?: 0L) / 1024.0).roundToInt()
        val swapUsedMb = (swapTotalMb - swapFreeMb).coerceAtLeast(0)
        return MemSnapshot(availMb, totalMb, swapUsedMb, swapTotalMb)
    }

    fun scanLaunchableApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(intent, 0)
        val seen = HashSet<String>()
        val apps = mutableListOf<AppEntry>()

        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val appInfo = ri.activityInfo.applicationInfo
            val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            apps += AppEntry(label, pkg, isSys)
        }

        return apps.sortedWith(
            compareBy<AppEntry> {
                when {
                    it.packageName.contains("musically") || it.packageName.contains("trill") -> 0
                    !it.isSystem -> 1
                    else -> 2
                }
            }.thenBy { it.label.lowercase() }
        )
    }

    fun collect(context: Context, targetPkg: String?): ForensicsResult {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val snap = readQuickSnapshot(context)
        val procMem = parseProcMemInfo()
        val shizukuReady = ShizukuBridge.isReady()
        val shizukuUid = if (shizukuReady) ShizukuBridge.getUid() else -1

        val gpu = queryGpuInfo()
        val boardPlatform = getSysProp("ro.board.platform")
        val hwName = getSysProp("ro.hardware")
        val memFusionOn = getSysProp("persist.vendor.swapfile_enable") == "true"
        val memFusionMb = getSysProp("persist.vendor.swapfile_size_mb").toIntOrNull() ?: 0
        val display = getDisplayInfo(context)
        val cpuLines = readCpuFreqs()

        val isPowerVr = gpu.renderer.contains("PowerVR", ignoreCase = true) ||
            boardPlatform.contains("sp9863", ignoreCase = true)

        val pm = context.packageManager
        val installedBloat = TRANSSION_BLOAT.filter { isPackageInstalled(pm, it) }
        val suspendedBloat = QuarantineStore.getBloatSuspended(context)
        val overlayAllowed = Settings.canDrawOverlays(context)

        val privThermals = if (shizukuReady) {
            ShizukuBridge.runCommand(
                "grep -H . /sys/class/thermal/thermal_zone*/type /sys/class/thermal/thermal_zone*/temp 2>/dev/null | head -n 10"
            )
        } else null

        val freezerState = if (shizukuReady) {
            ShizukuBridge.runCommand("settings get global cached_apps_freezer")
        } else null

        val topRamHogs = if (shizukuReady) {
            ShizukuBridge.runCommand("dumpsys meminfo 2>/dev/null | sed -n '/Total PSS by process:/,/Total PSS by OOM adjustment:/p' | head -n 16")
        } else null

        val targetAudit = if (shizukuReady && !targetPkg.isNullOrBlank()) {
            val dex = ShizukuBridge.runCommand(
                "dumpsys package $targetPkg 2>/dev/null | sed -n '/Dexopt state:/,/Compiler stats:/p' | head -n 10"
            )
            val mem = ShizukuBridge.runCommand(
                "dumpsys meminfo $targetPkg 2>/dev/null | grep -E 'TOTAL PSS|TOTAL:|Native Heap|Dalvik Heap|Views:|AppContexts:' | head -n 10"
            )
            "Dexopt:\n${dex.orEmpty().ifBlank { "(not yet compiled)" }}\n\nMeminfo:\n${mem.orEmpty().ifBlank { "(not currently in RAM)" }}"
        } else null

        val heavySwapPressure = snap.swapUsedMb > 700 || memInfo.lowMemory

        val badge = when {
            shizukuReady && heavySwapPressure -> "UID $shizukuUid READY • HIGH SWAP"
            shizukuReady -> "UID $shizukuUid READY • OPTIMIZED"
            heavySwapPressure -> "HIGH SWAP / RAM BOTTLENECK"
            else -> "UNPRIVILEGED MODE"
        }

        val summary = buildString {
            appendLine("Free RAM: ${snap.availMb} MB / ${snap.totalMb} MB | Swap Used: ${snap.swapUsedMb} / ${snap.swapTotalMb} MB")
            appendLine("AOSP Freezer: ${freezerState ?: "unknown"} | MemFusion Swapfile: ${if (memFusionOn && memFusionMb > 0) "$memFusionMb MB (eMMC!)" else "OFF"}")
            appendLine("Bloat Installed: ${installedBloat.size} | Quarantined: ${suspendedBloat.size}")
            appendLine("Session Frozen Apps: ${QuarantineStore.getSessionSuspended(context).size} | Overlay: ${if (overlayAllowed) "OK" else "Locked"}")
        }.trim()

        val report = buildString {
            appendLine("=== HYPERLAUNCH PHASE 4.5 REPORT ===")
            appendLine("Model: ${Build.MANUFACTURER} ${Build.MODEL} | Build: ${Build.DISPLAY}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | Go=${am.isLowRamDevice} | ABIs=${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Board: $boardPlatform | Hardware: $hwName | Display: $display")
            appendLine("Shizuku: ready=$shizukuReady | uid=$shizukuUid | OverlayAllowed=$overlayAllowed")
            appendLine("GPU: ${gpu.renderer} | PowerVR Guard=$isPowerVr")
            appendLine()
            appendLine("--- MEMORY & SWAP ---")
            appendLine("RAM: avail=${snap.availMb} MB / total=${snap.totalMb} MB | lowMemory=${memInfo.lowMemory}")
            appendLine("Swap: used=${snap.swapUsedMb} MB / total=${snap.swapTotalMb} MB | SwapCached=${(procMem["SwapCached"] ?: 0L) / 1024} MB")
            appendLine("MemFusion: enable=$memFusionOn | swapfile_size_mb=$memFusionMb")
            appendLine("cached_apps_freezer: ${freezerState ?: "Need Shizuku"}")
            if (!privThermals.isNullOrBlank()) appendLine("\nThermals:\n$privThermals")
            if (!topRamHogs.isNullOrBlank()) appendLine("\n--- TOP RAM PROCESSES ---\n$topRamHogs")
            if (!targetAudit.isNullOrBlank()) appendLine("\n--- TARGET AUDIT ($targetPkg) ---\n$targetAudit")
            appendLine()
            appendLine("--- CPU CORES ---")
            cpuLines.forEach { appendLine(it) }
            appendLine()
            appendLine("--- BLOAT STATUS (${installedBloat.size} installed, ${suspendedBloat.size} quarantined) ---")
            installedBloat.forEach { appendLine("$it [${if (it in suspendedBloat) "QUARANTINED" else "active"}]") }
        }

        return ForensicsResult(
            badge = badge,
            isWarning = heavySwapPressure || !shizukuReady,
            summary = summary,
            fullReport = report,
            memFusionActive = memFusionOn && memFusionMb > 0,
            memFusionMb = memFusionMb
        )
    }

    private fun parseProcMemInfo(): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        try {
            File("/proc/meminfo").forEachLine { line ->
                val parts = line.split(":", limit = 2)
                if (parts.size == 2) {
                    val key = parts[0].trim()
                    val num = parts[1].trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()
                    if (num != null) map[key] = num
                }
            }
        } catch (_: Throwable) {
        }
        return map
    }

    private fun readTextSafe(path: String): String? = try {
        File(path).readText().trim().ifEmpty { null }
    } catch (_: Throwable) {
        null
    }

    private fun readCpuFreqs(): List<String> {
        val cores = Runtime.getRuntime().availableProcessors()
        val list = mutableListOf("Cores: $cores")
        for (i in 0 until cores) {
            val cur = readTextSafe("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq")?.toLongOrNull()?.div(1000)
            val max = readTextSafe("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")?.toLongOrNull()?.div(1000)
            if (cur != null || max != null) {
                list += "cpu$i: cur=${cur ?: "?"} MHz, max=${max ?: "?"} MHz"
            }
        }
        return list
    }

    private fun getDisplayInfo(context: Context): String {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        @Suppress("DEPRECATION")
        val refresh = wm.defaultDisplay.refreshRate
        return "${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi} dpi (${"%.1f".format(refresh)} Hz)"
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean = try {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(pkg, 0)
        true
    } catch (_: Throwable) {
        false
    }

    private fun getSysProp(key: String): String = try {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "unknown") as? String).orEmpty().ifEmpty { "unknown" }
    } catch (_: Throwable) {
        "unknown"
    }

    private data class GpuInfo(val vendor: String, val renderer: String, val version: String)

    private fun queryGpuInfo(): GpuInfo {
        return try {
            val egl = EGLContext.getEGL() as EGL10
            val dpy = egl.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY)
            egl.eglInitialize(dpy, IntArray(2))
            val cfgAttr = intArrayOf(
                EGL10.EGL_RENDERABLE_TYPE, 4,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT,
                EGL10.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfig = IntArray(1)
            egl.eglChooseConfig(dpy, cfgAttr, configs, 1, numConfig)
            val cfg = configs[0] ?: return GpuInfo("unknown", "unknown", "unknown")
            val ctxAttr = intArrayOf(0x3098, 2, EGL10.EGL_NONE)
            val ctx = egl.eglCreateContext(dpy, cfg, EGL10.EGL_NO_CONTEXT, ctxAttr)
            val surfAttr = intArrayOf(EGL10.EGL_WIDTH, 1, EGL10.EGL_HEIGHT, 1, EGL10.EGL_NONE)
            val surf = egl.eglCreatePbufferSurface(dpy, cfg, surfAttr)
            egl.eglMakeCurrent(dpy, surf, surf, ctx)

            val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "unknown"
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "unknown"
            val version = GLES20.glGetString(GLES20.GL_VERSION) ?: "unknown"

            egl.eglMakeCurrent(dpy, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
            egl.eglDestroySurface(dpy, surf)
            egl.eglDestroyContext(dpy, ctx)
            egl.eglTerminate(dpy)
            GpuInfo(vendor, renderer, version)
        } catch (_: Throwable) {
            GpuInfo("unavailable", "unavailable", "unavailable")
        }
    }
}
