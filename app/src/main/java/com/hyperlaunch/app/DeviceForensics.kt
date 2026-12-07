package com.hyperlaunch.app

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.opengl.GLES20
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import kotlin.math.roundToInt

data class ForensicsResult(
    val badge: String,
    val isWarning: Boolean,
    val summary: String,
    val fullReport: String
)

object DeviceForensics {

    private val KNOWN_TARGETS = listOf(
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok (Asia/Trill)",
        "com.zhiliaoapp.musically.go" to "TikTok Lite"
    )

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

    fun collect(context: Context): ForensicsResult {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val procMem = parseProcMemInfo()
        val swapsText = readTextSafe("/proc/swaps")
        val gpu = queryGpuInfo()
        val boardPlatform = getSysProp("ro.board.platform")
        val hwName = getSysProp("ro.hardware")
        val display = getDisplayInfo(context)
        val cpuLines = readCpuFreqs()
        val thermals = readThermals()

        val totalRamMb = memInfo.totalMem / (1024.0 * 1024.0)
        val availRamMb = memInfo.availMem / (1024.0 * 1024.0)
        val swapTotalMb = (procMem["SwapTotal"] ?: 0L) / 1024.0
        val swapFreeMb = (procMem["SwapFree"] ?: 0L) / 1024.0
        val swapUsedMb = (swapTotalMb - swapFreeMb).coerceAtLeast(0.0)
        val zramSizeMb = readZramDiskSizeMb()

        val isPowerVr = gpu.renderer.contains("PowerVR", ignoreCase = true) ||
            boardPlatform.contains("sp9863", ignoreCase = true)

        val memFusionSuspected = swapTotalMb > 1536.0 && (zramSizeMb <= 0.0 || swapTotalMb > zramSizeMb + 256.0)
        val heavySwapPressure = swapUsedMb > 700.0 || memInfo.lowMemory

        val pm = context.packageManager
        val installedTargets = KNOWN_TARGETS.mapNotNull { (pkg, label) ->
            getAppVersion(pm, pkg)?.let { "$label ($pkg) v$it" }
        }
        val activeBloat = TRANSSION_BLOAT.filter { isPackageEnabled(pm, it) }

        val warnings = mutableListOf<String>()
        if (memInfo.lowMemory || availRamMb < 450.0) {
            warnings += "Critical free RAM (${availRamMb.roundToInt()} MB free)"
        }
        if (memFusionSuspected) {
            warnings += "eMMC Swap / MemFusion detected (${swapTotalMb.roundToInt()} MB total swap)"
        }
        if (heavySwapPressure) {
            warnings += "Heavy swap usage (${swapUsedMb.roundToInt()} MB actively swapped)"
        }
        if (isPowerVr) {
            warnings += "PowerVR GPU detected -> OpenGL ES safe-mode locked (Vulkan blocked)"
        }

        val badge = when {
            heavySwapPressure || availRamMb < 400 -> "HIGH SWAP / RAM BOTTLENECK"
            memFusionSuspected -> "MEMFUSION DETECTED (THROTTLING RISK)"
            else -> "BASELINE CAPTURED"
        }

        val summary = buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Free RAM: ${availRamMb.roundToInt()} MB / ${totalRamMb.roundToInt()} MB (LowMem=${memInfo.lowMemory})")
            appendLine("Swap Used: ${swapUsedMb.roundToInt()} MB / ${swapTotalMb.roundToInt()} MB (zRAM=${if (zramSizeMb > 0) "${zramSizeMb.roundToInt()} MB" else "unreadable"})")
            appendLine("GPU: ${gpu.renderer}")
            appendLine("HiOS/Bloat Active: ${activeBloat.size} packages")
            if (warnings.isNotEmpty()) {
                appendLine("Flags: ${warnings.joinToString(" | ")}")
            }
        }.trim()

        val report = buildString {
            appendLine("=== HYPERLAUNCH PHASE 1 REPORT ===")
            appendLine("Model: ${Build.MANUFACTURER} ${Build.MODEL} | Device: ${Build.DEVICE} | Product: ${Build.PRODUCT}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | GoFlag=${am.isLowRamDevice}")
            appendLine("Build: ${Build.DISPLAY}")
            appendLine("Board: $boardPlatform | Hardware: $hwName | ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Display: $display")
            appendLine()
            appendLine("--- GPU (EGL Probe) ---")
            appendLine("Vendor: ${gpu.vendor}")
            appendLine("Renderer: ${gpu.renderer}")
            appendLine("Version: ${gpu.version}")
            appendLine("PowerVR Vulkan Guard: ${if (isPowerVr) "ACTIVE (use skiagl/skiaglthreaded)" else "Not PowerVR"}")
            appendLine()
            appendLine("--- MEMORY & SWAP ---")
            appendLine("ActivityManager Total: ${totalRamMb.roundToInt()} MB | Avail: ${availRamMb.roundToInt()} MB | Threshold: ${(memInfo.threshold / (1024 * 1024))} MB | lowMemory=${memInfo.lowMemory}")
            listOf("MemTotal", "MemFree", "MemAvailable", "Buffers", "Cached", "SwapCached", "SwapTotal", "SwapFree", "Active", "Inactive", "Dirty", "Writeback").forEach { key ->
                procMem[key]?.let { kb -> appendLine("$key: ${kb / 1024} MB ($kb kB)") }
            }
            appendLine("zRAM disksize: ${if (zramSizeMb >= 0) "${zramSizeMb.roundToInt()} MB" else "Permission restricted (normal without root/ADB)"}")
            appendLine("/proc/swaps:\n${swapsText ?: "Permission restricted (will read via Shizuku/ADB in Phase 2)"}")
            appendLine()
            appendLine("--- CPU CORES ---")
            cpuLines.forEach { appendLine(it) }
            appendLine()
            appendLine("--- THERMALS ---")
            if (thermals.isEmpty()) appendLine("Unavailable without ADB/Shizuku") else thermals.forEach { appendLine(it) }
            appendLine()
            appendLine("--- INSTALLED TARGETS ---")
            if (installedTargets.isEmpty()) appendLine("No TikTok variant detected") else installedTargets.forEach { appendLine(it) }
            appendLine()
            appendLine("--- ENABLED TRANSSION/BLOAT (${activeBloat.size}) ---")
            if (activeBloat.isEmpty()) appendLine("None detected") else activeBloat.forEach { appendLine(it) }
        }

        return ForensicsResult(
            badge = badge,
            isWarning = heavySwapPressure || memFusionSuspected,
            summary = summary,
            fullReport = report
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

    private fun readThermals(): List<String> {
        val result = mutableListOf<String>()
        try {
            val dir = File("/sys/class/thermal")
            dir.listFiles()?.filter { it.name.startsWith("thermal_zone") }?.sortedBy { it.name }?.take(8)?.forEach { zone ->
                val type = readTextSafe("${zone.absolutePath}/type") ?: zone.name
                val raw = readTextSafe("${zone.absolutePath}/temp")?.toDoubleOrNull()
                if (raw != null) {
                    val celsius = if (raw > 1000) raw / 1000.0 else raw
                    result += "$type: ${"%.1f".format(celsius)}°C"
                }
            }
        } catch (_: Throwable) {
        }
        return result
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

    private fun getAppVersion(pm: PackageManager, pkg: String): String? = try {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(pkg, 0).versionName ?: "installed"
    } catch (_: Throwable) {
        null
    }

    private fun isPackageEnabled(pm: PackageManager, pkg: String): Boolean = try {
        @Suppress("DEPRECATION")
        val info: ApplicationInfo = pm.getApplicationInfo(pkg, 0)
        info.enabled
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
