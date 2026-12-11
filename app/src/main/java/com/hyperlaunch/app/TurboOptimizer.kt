package com.hyperlaunch.app

import android.content.Context
import kotlin.math.roundToInt

enum class ScalePreset(val label: String, val factor: Double) {
    NATIVE("Native (1.0x • 720p)", 1.0),
    CRISP_85("Crisp (0.85x • -28% GPU)", 0.85),
    TURBO_75("Turbo (0.75x • -44% GPU)", 0.75),
    MAX_67("Max FPS (0.67x • -55% GPU)", 0.67);

    override fun toString(): String = label
}

object TurboOptimizer {

    private val SAFE_PKG = Regex("^[a-zA-Z0-9._]+$")

    fun getDexoptStatus(pkg: String): String {
        if (!ShizukuBridge.isReady() || !SAFE_PKG.matches(pkg)) return "Unavailable"
        return ShizukuBridge.runCommand(
            "dumpsys package $pkg | sed -n '/Dexopt state:/,/Compiler stats:/p' | head -n 10"
        )?.ifBlank { "No dexopt output" } ?: "Unavailable"
    }

    fun compileApp(pkg: String, mode: String): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")
        if (!SAFE_PKG.matches(pkg)) return QuarantineReport(false, "Invalid Package", pkg)
        val safeMode = if (mode == "speed") "speed" else "speed-profile"

        val cmd = "cmd package compile -m $safeMode -f $pkg; " +
            "cmd package compile -m $safeMode --secondary-dex -f $pkg 2>/dev/null || true"
        val out = ShizukuBridge.runCommand(cmd, 120) ?: ""
        val afterDex = getDexoptStatus(pkg)
        val ok = !out.startsWith("TIMEOUT") && !out.startsWith("[exit=")
        return QuarantineReport(
            ok = ok,
            title = if (ok) "ART Compiled ($safeMode + Secondary)" else "Compile Issue ($safeMode)",
            details = "Target: $pkg\nResult: ${out.ifBlank { "Success" }}\n\n$afterDex"
        )
    }

    fun isWmSizeOverridden(): Boolean {
        if (!ShizukuBridge.isReady()) return false
        return ShizukuBridge.runCommand("wm size")?.contains("Override size:") == true
    }

    fun applyDisplayAndCompositorBoost(context: Context, preset: ScalePreset): String {
        if (!ShizukuBridge.isReady()) return "Shizuku disconnected"

        val cmds = mutableListOf(
            "settings put global window_animation_scale 0.0",
            "settings put global transition_animation_scale 0.0",
            "settings put global animator_duration_scale 0.5",
            "settings put global disable_window_blurs 1",
            "settings put global accessibility_reduce_transparency 1"
        )

        var appliedDesc = "WinAnim=0, AnimDur=0.5, Blurs=OFF"
        if (preset != ScalePreset.NATIVE) {
            val baseSize = ShizukuBridge.runCommand("wm size") ?: ""
            val baseDens = ShizukuBridge.runCommand("wm density") ?: ""
            val sizeMatch = Regex("Physical size:\\s*(\\d+)x(\\d+)").find(baseSize)
            val densMatch = Regex("Physical density:\\s*(\\d+)").find(baseDens)

            val w = sizeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 720
            val h = sizeMatch?.groupValues?.get(2)?.toIntOrNull() ?: 1612
            val dpi = densMatch?.groupValues?.get(1)?.toIntOrNull() ?: 320

            // 16-pixel alignment for PowerVR tiles & H.264/HEVC video macroblocks
            val newW = ((w * preset.factor) / 16.0).roundToInt() * 16
            val newH = ((h * preset.factor) / 16.0).roundToInt() * 16
            val newDpi = (dpi * preset.factor).roundToInt().coerceAtLeast(140)

            cmds += "wm size ${newW}x${newH}"
            cmds += "wm density $newDpi"
            QuarantineStore.setDisplayScaled(context, true)
            appliedDesc = "${newW}x${newH} @ ${newDpi}dpi + Blurs=OFF"
        }

        ShizukuBridge.runCommand(cmds.joinToString("; "), 15)
        return appliedDesc
    }

    fun resetDisplayAndCompositor(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val cmds = listOf(
            "wm size reset",
            "wm density reset",
            "settings put global window_animation_scale 1.0",
            "settings put global transition_animation_scale 1.0",
            "settings put global animator_duration_scale 1.0",
            "settings put global disable_window_blurs 0",
            "settings put global accessibility_reduce_transparency 0"
        )
        ShizukuBridge.runCommand(cmds.joinToString("; "), 15)
        QuarantineStore.setDisplayScaled(context, false)
        QuarantineStore.setActiveTargetPkg(context, null)

        return QuarantineReport(
            ok = true,
            title = "Display & Compositor Restored",
            details = "Native resolution, DPI, blurs, and animations restored."
        )
    }

    fun resetGfxStats(pkg: String) {
        if (ShizukuBridge.isReady() && SAFE_PKG.matches(pkg)) {
            ShizukuBridge.runCommand("dumpsys gfxinfo $pkg reset")
        }
    }

    fun readGfxBenchmark(pkg: String): String {
        if (!ShizukuBridge.isReady() || !SAFE_PKG.matches(pkg)) return "Connect Shizuku first."
        val out = ShizukuBridge.runCommand(
            "dumpsys gfxinfo $pkg | grep -E 'Total frames rendered:|Janky frames:|50th percentile:|90th percentile:|95th percentile:|99th percentile:|Number Missed Vsync:|Number High input latency:|Number Slow UI thread:|Total GPU memory' | head -n 16"
        )
        return if (out.isNullOrBlank()) {
            "No frame data for $pkg yet. Open and scroll $pkg for 15s, then return and tap Benchmark."
        } else {
            "=== GFXINFO FRAME BENCHMARK ($pkg) ===\n$out"
        }
    }
}
