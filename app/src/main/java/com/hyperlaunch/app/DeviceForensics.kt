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

data class ForensicsResult(
    val badge: String,
    val isWarning: Boolean,
    val summary: String,
    val fullReport: String
)

object DeviceForensics {

    private val TRANSSION_BLOAT = listOf(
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

        val procMem = parseProcMemInfo()
        val shizukuReady = ShizukuBridge.isReady()
        val shizukuUid = if (shizukuReady) ShizukuBridge.getUid() else -1

        val swapsText = if (shizukuReady) {
            ShizukuBridge.runCommand("cat /proc/swaps")
        } else {
            readTextSafe("/proc/swaps")
        }

        val zramDetail = if (shizukuReady) {
            ShizukuBridge.runCommand(
                "echo disksize=$(cat /sys/block/zram0/disksize 2>/dev/null); " +
                    "echo algo=$(cat /sys/block/zram0/comp_algorithm 2>/dev/null); " +
                    "echo mm_stat=$(cat /sys/block/zram0/mm_stat 2>/dev/null)"
            )
        } else {
            null
        }

        val zramSizeMb = extractZramMb(zramDetail) ?: readZramDiskSizeMb()
        val gpu = queryGpuInfo()
        val boardPlatform = getSysProp("ro.board.platform")
        val hwName = getSysProp("ro.hardware")
        val display = getDisplayInfo(context)
        val cpuLines = readCpuFreqs()

        val totalRamMb = memInfo.totalMem / (1024.0 * 1024.0)
        val availRamMb = memInfo.availMem / (1024.0 * 1024.0)
        val swapTotalMb = (procMem["SwapTotal"] ?: 0L) / 1024.0
        val swapFreeMb = (procMem["SwapFree"] ?: 0L) / 1024.0
        val swapUsedMb = (swapTotalMb - swapFreeMb).coerceAtLeast(0.0)

        val isPowerVr = gpu.renderer.contains("PowerVR", ignoreCase = true) ||
            boardPlatform.contains("sp9863", ignoreCase = true)

        val pm = context.packageManager
        val activeBloat = TRANSSION_BLOAT.filter { isPackageEnabled(pm, it) }
        val overlayAllowed = Settings.canDrawOverlays(context)

        val privThermals = if (shizukuReady) {
            ShizukuBridge.runCommand(
                "for z in /sys/class/thermal/thermal_zone*; do " +
                    "echo \"$(cat $z/type 2>/dev/null): $(cat $z/temp 2>/dev/null)\"; done | head -n 10"
            )
        } else null

        val privProps = if (shizukuReady) {
            ShizukuBridge.runCommand(
                "getprop | grep -iE 'zram|swap|memfusion|ram|hwui|lmk|freezer' | head -n 25"
            )
        } else null

        val freezerState = if (shizukuReady) {
            ShizukuBridge.runCommand("settings get global cached_apps_freezer")
        } else null

        val topRamHogs = if (shizukuReady) {
            ShizukuBridge.runCommand("dumpsys meminfo | sed -n '/Total PSS by process:/,/Total PSS by OOM adjustment:/p' | head -n 18")
        } else null

        val targetAudit = if (shizukuReady && !targetPkg.isNullOrBlank()) {
            val dex = ShizukuBridge.runCommand("dumpsys package $targetPkg | grep -E 'versionCode|status=|reason=|arm' | head -n 10")
            val mem = ShizukuBridge.runCommand("dumpsys meminfo $targetPkg | grep -E 'TOTAL|Native Heap|Dalvik Heap|Views:|AppContexts:' | head -n 10")
            "Dexopt:\n$dex\n\nMeminfo:\n$mem"
        } else null

        val heavySwapPressure = swapUsedMb > 700.0 || memInfo.lowMemory

        val badge = when {
            shizukuReady && heavySwapPressure -> "UID $shizukuUid ACTIVE • HIGH SWAP"
            shizukuReady -> "UID $shizukuUid ACTIVE • READY"
            heavySwapPressure -> "HIGH SWAP / RAM BOTTLENECK"
            else -> "UNPRIVILEGED MODE"
        }

        val summary = buildString {
            appendLine("Free RAM: ${availRamMb.roundToInt()} MB / ${totalRamMb.roundToInt()} MB | Swap Used: ${swapUsedMb.roundToInt()} / ${swapTotalMb.roundToInt()} MB")
            appendLine("Shizuku Bridge: ${if (shizukuReady) "CONNECTED (UID=$shizukuUid)" else "Not connected yet"}")
            appendLine("Android Go Overlay: ${if (overlayAllowed) "UNLOCKED" else "Blocked by Go OS"}")
            appendLine("Target: ${targetPkg ?: "None selected"} | HiOS Bloat Active: ${activeBloat.size}")
        }.trim()

        val report = buildString {
            appendLine("=== HYPERLAUNCH PHASE 2 REPORT ===")
            appendLine("Model: ${Build.MANUFACTURER} ${Build.MODEL} | Build: ${Build.DISPLAY}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | GoFlag=${am.isLowRamDevice} | ABIs=${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Board: $boardPlatform | Hardware: $hwName | Display: $display")
            appendLine("Shizuku: ready=$shizukuReady | uid=$shizukuUid | OverlayAllowed=$overlayAllowed")
            appendLine("GPU: ${gpu.renderer} (${gpu.version}) | PowerVR Guard=$isPowerVr")
            appendLine()
            appendLine("--- MEMORY & SWAP ---")
            appendLine("RAM: avail=${availRamMb.roundToInt()} MB / total=${totalRamMb.roundToInt()} MB | lowMemory=${memInfo.lowMemory}")
            appendLine("Swap: used=${swapUsedMb.roundToInt()} MB / total=${swapTotalMb.roundToInt()} MB | SwapCached=${(procMem["SwapCached"] ?: 0L) / 1024} MB")
            appendLine("zRAM size: ${if (zramSizeMb >= 0) "${zramSizeMb.roundToInt()} MB" else "Restricted"}")
            if (!zramDetail.isNullOrBlank()) appendLine("zRAM sysfs:\n$zramDetail")
            appendLine("/proc/swaps:\n${swapsText ?: "Restricted without Shizuku"}")
            appendLine()
            appendLine("--- PRIVILEGED SYSTEM STATE ---")
            appendLine("cached_apps_freezer: ${freezerState ?: "Need Shizuku"}")
            if (!privProps.isNullOrBlank()) appendLine("System Props:\n$privProps")
            if (!privThermals.isNullOrBlank()) appendLine("Thermals:\n$privThermals")
            if (!topRamHogs.isNullOrBlank()) appendLine("\n--- TOP RAM PROCESSES ---\n$topRamHogs")
            if (!targetAudit.isNullOrBlank()) appendLine("\n--- TARGET AUDIT ($targetPkg) ---\n$targetAudit")
            appendLine()
            appendLine("--- CPU CORES ---")
            cpuLines.forEach { appendLine(it) }
            appendLine()
            appendLine("--- ENABLED TRANSSION/BLOAT (${activeBloat.size}) ---")
            activeBloat.forEach { appendLine(it) }
        }

        return ForensicsResult(
            badge = badge,
            isWarning = heavySwapPressure || !shizukuReady,
            summary = summary,
            fullReport = report
        )
    }

    private fun extractZramMb(zramDetail: String?): Double? {
        if (zramDetail.isNullOrBlank()) return null
        val match = Regex("disksize=(\\d+)").find(zramDetail) ?: return null
        val bytes = match.groupValues[1].toLongOrNull() ?: return null
        return bytes / (1024.0 * 1024.0)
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

    private fun readZramDiskSizeMb(): Double {
        val txt = readTextSafe("/sys/block/zram0/disksize")?.toLongOrNull() ?: return -1.0
        return txt / (1024.0 * 1024.0)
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

    private fun isPackageEnabled(pm: PackageManager, pkg: String): Boolean = try {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(pkg, 0).enabled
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
