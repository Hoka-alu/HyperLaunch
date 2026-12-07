package com.hyperlaunch.app

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import kotlin.math.roundToInt

data class RunningHog(
    val packageName: String,
    val pssMb: Int
)

data class QuarantineReport(
    val ok: Boolean,
    val title: String,
    val details: String
)

object QuarantineEngine {

    private val SAFE_PKG_REGEX = Regex("^[a-zA-Z0-9._]+$")

    private val EXACT_PROTECTED = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.android.deskclock",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.networkstack",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.termux",
        "com.termux.api",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.facebook.orca",
        ShizukuBridge.SHIZUKU_PKG
    )

    private val PREFIX_PROTECTED = listOf(
        "com.android.providers.",
        "com.android.server.",
        "com.google.android.ext.",
        "com.transsion.hilauncher",
        "com.android.launcher"
    )

    fun applySystemZeroSwapTune(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val cmds = listOf(
            "settings put global cached_apps_freezer enabled",
            "device_config set_sync_disabled_for_tests persistent",
            "device_config put activity_manager_native_boot use_freezer true",
            "settings put global settings_enable_monitor_phantom_procs false",
            "pm trim-caches 4096M"
        )
        val out = ShizukuBridge.runCommand(cmds.joinToString("; ")) ?: "null"
        val verify = ShizukuBridge.runCommand("settings get global cached_apps_freezer") ?: "?"
        QuarantineStore.setSystemTuneEnabled(context, verify.contains("enabled"))

        return QuarantineReport(
            ok = true,
            title = "AOSP Freezer & Cache Tune Applied",
            details = "cached_apps_freezer=$verify\nPhantom proc kill disabled + 4GB cache trim.\nOutput: ${out.ifBlank { "OK" }}"
        )
    }

    fun revertSystemZeroSwapTune(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val cmds = listOf(
            "settings put global cached_apps_freezer device_default",
            "device_config set_sync_disabled_for_tests none",
            "settings delete global settings_enable_monitor_phantom_procs"
        )
        ShizukuBridge.runCommand(cmds.joinToString("; "))
        QuarantineStore.setSystemTuneEnabled(context, false)

        return QuarantineReport(
            ok = true,
            title = "System Tune Reverted",
            details = "Restored cached_apps_freezer=device_default and default sync policy."
        )
    }

    fun quarantineHiOsBloat(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val pm = context.packageManager
        val targets = DeviceForensics.TRANSSION_BLOAT.filter { pkg ->
            SAFE_PKG_REGEX.matches(pkg) && isInstalled(pm, pkg)
        }
        if (targets.isEmpty()) {
            return QuarantineReport(true, "No Bloat Found", "No Transsion/Meta bloat packages present.")
        }

        val before = DeviceForensics.readQuickSnapshot(context)
        val script = buildString {
            for (pkg in targets) {
                appendLine("cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore 2>/dev/null")
                appendLine("cmd appops set $pkg WAKE_LOCK ignore 2>/dev/null")
                appendLine("am set-standby-bucket $pkg restricted 2>/dev/null")
                appendLine("pm suspend --user 0 $pkg 2>/dev/null")
                appendLine("am force-stop $pkg 2>/dev/null")
            }
        }
        val out = ShizukuBridge.runCommand(script) ?: ""
        QuarantineStore.setBloatSuspended(context, targets.toSet())
        val after = DeviceForensics.readQuickSnapshot(context)
        val delta = after.availMb - before.availMb

        return QuarantineReport(
            ok = true,
            title = "Quarantined ${targets.size} Bloat Services",
            details = "Free RAM: ${before.availMb} MB -> ${after.availMb} MB (${if (delta >= 0) "+$delta" else "$delta"} MB)\n" +
                "Suspended & restricted:\n${targets.joinToString("\n")}\n${out.take(300)}".trim()
        )
    }

    fun restoreHiOsBloat(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val saved = QuarantineStore.getBloatSuspended(context)
        val targets = (saved + DeviceForensics.TRANSSION_BLOAT).filter {
            SAFE_PKG_REGEX.matches(it) && isInstalled(context.packageManager, it)
        }
        val script = buildString {
            for (pkg in targets) {
                appendLine("pm unsuspend --user 0 $pkg 2>/dev/null")
                appendLine("cmd appops reset --user 0 $pkg 2>/dev/null")
                appendLine("am set-standby-bucket $pkg active 2>/dev/null")
            }
        }
        ShizukuBridge.runCommand(script)
        QuarantineStore.setBloatSuspended(context, emptySet())

        return QuarantineReport(
            ok = true,
            title = "Restored ${targets.size} Bloat Packages",
            details = "All HiOS/Meta packages unsuspended and AppOps reset."
        )
    }

    fun findActiveRamHogs(context: Context, targetPkg: String?): List<RunningHog> {
        val raw = ShizukuBridge.runCommand(
            "dumpsys meminfo | sed -n '/Total PSS by process:/,/Total PSS by OOM adjustment:/p' | head -n 40"
        ) ?: return emptyList()

        val pm = context.packageManager
        val imePkg = getCurrentImePackage(context)
        val regex = Regex("^\\s*([\\d,]+)K:\\s+([a-zA-Z0-9._:-]+)\\s+\\(pid\\s+\\d+")
        val totals = LinkedHashMap<String, Int>()

        for (line in raw.lines()) {
            val m = regex.find(line) ?: continue
            val kb = m.groupValues[1].replace(",", "").toIntOrNull() ?: continue
            val proc = m.groupValues[2]
            val basePkg = proc.substringBefore(':')
            if (!SAFE_PKG_REGEX.matches(basePkg)) continue
            if (isProtected(context, basePkg, targetPkg, imePkg)) continue
            if (!isInstalled(pm, basePkg)) continue
            totals[basePkg] = (totals[basePkg] ?: 0) + (kb / 1024.0).roundToInt()
        }

        return totals.entries
            .map { RunningHog(it.key, it.value) }
            .filter { it.pssMb >= 10 }
            .sortedByDescending { it.pssMb }
    }

    fun runPreLaunchQuarantine(
        context: Context,
        targetPkg: String,
        deepSuspendHogs: Boolean
    ): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val before = DeviceForensics.readQuickSnapshot(context)
        val hogs = findActiveRamHogs(context, targetPkg)

        val newlyRestricted = QuarantineStore.getSessionRestricted(context).toMutableSet()
        val newlySuspended = QuarantineStore.getSessionSuspended(context).toMutableSet()

        val script = buildString {
            // Shrink HiLauncher cached icons safely without killing launcher
            appendLine("am send-trim-memory com.transsion.hilauncher.upgrade COMPLETE 2>/dev/null")
            appendLine("am send-trim-memory com.transsion.hilauncher COMPLETE 2>/dev/null")

            for (hog in hogs) {
                val p = hog.packageName
                appendLine("cmd appops set $p RUN_ANY_IN_BACKGROUND ignore 2>/dev/null")
                appendLine("am set-standby-bucket $p restricted 2>/dev/null")
                newlyRestricted.add(p)
                if (deepSuspendHogs) {
                    appendLine("pm suspend --user 0 $p 2>/dev/null")
                    newlySuspended.add(p)
                }
                appendLine("am force-stop $p 2>/dev/null")
            }

            appendLine("pm trim-caches 4096M 2>/dev/null")
            // Ensure target app itself is active and unrestricted
            if (SAFE_PKG_REGEX.matches(targetPkg)) {
                appendLine("pm unsuspend --user 0 $targetPkg 2>/dev/null")
                appendLine("am set-standby-bucket $targetPkg active 2>/dev/null")
            }
        }

        ShizukuBridge.runCommand(script)
        QuarantineStore.setSessionRestricted(context, newlyRestricted)
        QuarantineStore.setSessionSuspended(context, newlySuspended)

        val after = DeviceForensics.readQuickSnapshot(context)
        val freedMb = after.availMb - before.availMb
        val swapDelta = before.swapUsedMb - after.swapUsedMb

        val hogSummary = if (hogs.isEmpty()) {
            "No extra background RAM hogs running."
        } else {
            hogs.joinToString("\n") { "- ${it.packageName} (~${it.pssMb} MB)" }
        }

        return QuarantineReport(
            ok = true,
            title = "Free RAM: ${before.availMb} -> ${after.availMb} MB (${if (freedMb >= 0) "+$freedMb" else "$freedMb"} MB)",
            details = "Swap Used: ${before.swapUsedMb} -> ${after.swapUsedMb} MB (freed $swapDelta MB)\n" +
                "Mode: ${if (deepSuspendHogs) "Deep-Suspend + Force-Stop" else "Force-Stop + Background Restrict"}\n" +
                "Quarantined (${hogs.size}):\n$hogSummary"
        )
    }

    fun restoreSessionApps(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val suspended = QuarantineStore.getSessionSuspended(context)
        val restricted = QuarantineStore.getSessionRestricted(context)
        val all = (suspended + restricted).filter { SAFE_PKG_REGEX.matches(it) }

        if (all.isEmpty()) {
            return QuarantineReport(true, "Nothing to Restore", "No session-quarantined apps recorded.")
        }

        val script = buildString {
            for (pkg in all) {
                if (pkg in suspended) {
                    appendLine("pm unsuspend --user 0 $pkg 2>/dev/null")
                }
                appendLine("cmd appops reset --user 0 $pkg 2>/dev/null")
                appendLine("am set-standby-bucket $pkg active 2>/dev/null")
            }
        }
        ShizukuBridge.runCommand(script)
        QuarantineStore.setSessionSuspended(context, emptySet())
        QuarantineStore.setSessionRestricted(context, emptySet())

        return QuarantineReport(
            ok = true,
            title = "Session Restored (${all.size} Apps)",
            details = "Unsuspended and reset background permissions for:\n${all.joinToString("\n")}"
        )
    }

    private fun isProtected(
        context: Context,
        pkg: String,
        targetPkg: String?,
        imePkg: String?
    ): Boolean {
        if (pkg == context.packageName || pkg == targetPkg || pkg == imePkg) return true
        if (pkg in EXACT_PROTECTED) return true
        return PREFIX_PROTECTED.any { pkg.startsWith(it) }
    }

    private fun getCurrentImePackage(context: Context): String? = try {
        val ime = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ime?.substringBefore('/')?.takeIf { SAFE_PKG_REGEX.matches(it) }
    } catch (_: Throwable) {
        null
    }

    private fun isInstalled(pm: PackageManager, pkg: String): Boolean = try {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(pkg, 0)
        true
    } catch (_: Throwable) {
        false
    }
}
