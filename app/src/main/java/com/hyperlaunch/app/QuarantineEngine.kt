package com.hyperlaunch.app

import android.content.Context
import android.content.pm.ApplicationInfo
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

    private val NEVER_TOUCH = setOf(
        "android",
        "system",
        "system_server",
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
        "com.android.chrome",
        "com.google.android.webview",
        "com.google.android.trichromelibrary",
        "com.google.android.gm",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.ims",
        "com.termux",
        "com.termux.api",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.facebook.orca",
        ShizukuBridge.SHIZUKU_PKG
    )

    private val SAFE_PREINSTALLED_TRIMS = setOf(
        "com.google.android.youtube",
        "com.google.android.tts",
        "com.google.android.apps.nbu.files",
        "com.android.vending",
        "com.google.android.apps.photos",
        "com.google.android.apps.maps"
    )

    fun grantSelfPermissions(context: Context) {
        if (!ShizukuBridge.isReady()) return
        val pkg = context.packageName
        val shizuku = ShizukuBridge.SHIZUKU_PKG
        val cmd = buildString {
            appendLine("settings put global adb_allowed_connection_time 0 2>/dev/null")
            appendLine("appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null")
            appendLine("appops set $pkg GET_USAGE_STATS allow 2>/dev/null")
            appendLine("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS 2>/dev/null")
            for (p in listOf(pkg, shizuku)) {
                appendLine("dumpsys deviceidle whitelist +$p 2>/dev/null")
                appendLine("appops set $p RUN_IN_BACKGROUND allow 2>/dev/null")
                appendLine("appops set $p RUN_ANY_IN_BACKGROUND allow 2>/dev/null")
                appendLine("appops set $p AUTO_START allow 2>/dev/null")
                appendLine("am set-standby-bucket $p active 2>/dev/null")
            }
        }
        ShizukuBridge.runCommand(cmd, 15)
    }

    fun applySystemZeroSwapTune(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val cmds = listOf(
            "settings put global cached_apps_freezer enabled",
            "device_config set_sync_disabled_for_tests persistent",
            "device_config put activity_manager_native_boot use_freezer true",
            "device_config put activity_manager max_phantom_processes 2147483647",
            "settings put global settings_enable_monitor_phantom_procs false",
            "pm trim-caches 4096M"
        )
        ShizukuBridge.runCommand(cmds.joinToString("; "), 20)
        val verify = ShizukuBridge.runCommand(
            "echo global=$(settings get global cached_apps_freezer); " +
                "dumpsys activity settings | grep -iE 'use_freezer|max_phantom_processes' | head -n 4; " +
                "ls -d /sys/fs/cgroup/uid_0/cgroup.freeze /dev/freezer 2>/dev/null || echo no_kernel_freezer_node"
        ) ?: "?"
        QuarantineStore.setSystemTuneEnabled(context, verify.contains("enabled"))

        return QuarantineReport(
            ok = true,
            title = "AOSP Freezer & Cache Tune Applied",
            details = "4GB caches trimmed + phantom limit raised.\nKernel probe:\n$verify"
        )
    }

    fun revertSystemZeroSwapTune(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val cmds = listOf(
            "settings put global cached_apps_freezer device_default",
            "device_config set_sync_disabled_for_tests none",
            "device_config delete activity_manager max_phantom_processes",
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
            SAFE_PKG_REGEX.matches(pkg) && getAppInfoSafe(pm, pkg) != null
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
        ShizukuBridge.runCommand(script, 25)
        QuarantineStore.setBloatSuspended(context, targets.toSet())
        val after = DeviceForensics.readQuickSnapshot(context)
        val delta = after.availMb - before.availMb

        return QuarantineReport(
            ok = true,
            title = "Quarantined ${targets.size} Bloat Services",
            details = "Free RAM: ${before.availMb} MB -> ${after.availMb} MB (${if (delta >= 0) "+$delta" else "$delta"} MB)\n" +
                targets.joinToString("\n")
        )
    }

    fun restoreHiOsBloat(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val saved = QuarantineStore.getBloatSuspended(context)
        val targets = (saved + DeviceForensics.TRANSSION_BLOAT).filter {
            SAFE_PKG_REGEX.matches(it) && getAppInfoSafe(context.packageManager, it) != null
        }
        val script = buildString {
            for (pkg in targets) {
                appendLine("pm unsuspend --user 0 $pkg 2>/dev/null")
                appendLine("cmd appops reset --user 0 $pkg 2>/dev/null")
                appendLine("am set-standby-bucket $pkg active 2>/dev/null")
            }
        }
        ShizukuBridge.runCommand(script, 25)
        QuarantineStore.setBloatSuspended(context, emptySet())

        return QuarantineReport(
            ok = true,
            title = "Restored ${targets.size} Bloat Packages",
            details = "All HiOS/Meta packages unsuspended and AppOps reset."
        )
    }

    fun findActiveRamHogs(context: Context, targetPkg: String?): List<RunningHog> {
        val raw = ShizukuBridge.runCommand(
            "dumpsys meminfo 2>/dev/null | sed -n '/Total PSS by process:/,/Total PSS by OOM adjustment:/p' | head -n 45"
        ) ?: return emptyList()

        val pm = context.packageManager
        val imePkg = getCurrentImePackage(context)
        val regex = Regex("^\\s*([\\d,]+)K:\\s+([a-zA-Z0-9._:-]+)\\s+\\(pid\\s+\\d+")
        val totals = LinkedHashMap<String, Int>()

        for (line in raw.lines()) {
            val m = regex.find(line) ?: continue
            val kb = m.groupValues[1].replace(",", "").toIntOrNull() ?: continue
            val basePkg = m.groupValues[2].substringBefore(':')
            if (!basePkg.contains('.')) continue
            if (!SAFE_PKG_REGEX.matches(basePkg)) continue
            if (basePkg == context.packageName || basePkg == targetPkg || basePkg == imePkg) continue
            if (basePkg in NEVER_TOUCH) continue

            val appInfo = getAppInfoSafe(pm, basePkg) ?: continue
            val isAnySystemApp = ((appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) ||
                ((appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)

            if (isAnySystemApp && basePkg !in SAFE_PREINSTALLED_TRIMS) continue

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
            appendLine("am send-trim-memory com.transsion.hilauncher.upgrade COMPLETE 2>/dev/null")
            appendLine("am send-trim-memory com.transsion.hilauncher.upgrade:personalizedService COMPLETE 2>/dev/null")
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
            if (SAFE_PKG_REGEX.matches(targetPkg)) {
                appendLine("pm unsuspend --user 0 $targetPkg 2>/dev/null")
                appendLine("am set-standby-bucket $targetPkg active 2>/dev/null")
            }
        }

        ShizukuBridge.runCommand(script, 25)
        QuarantineStore.setSessionRestricted(context, newlyRestricted)
        QuarantineStore.setSessionSuspended(context, newlySuspended)

        val after = DeviceForensics.readQuickSnapshot(context)
        val freedMb = after.availMb - before.availMb
        val swapDelta = before.swapUsedMb - after.swapUsedMb

        val hogSummary = if (hogs.isEmpty()) {
            "No unsafe/extra hogs active."
        } else {
            hogs.joinToString("\n") { "- ${it.packageName} (~${it.pssMb} MB)" }
        }

        return QuarantineReport(
            ok = true,
            title = "Free RAM: ${before.availMb} -> ${after.availMb} MB (${if (freedMb >= 0) "+$freedMb" else "$freedMb"} MB)",
            details = "Swap: ${before.swapUsedMb} -> ${after.swapUsedMb} MB (freed $swapDelta MB)\n" +
                "Quarantined (${hogs.size} safe targets):\n$hogSummary"
        )
    }

    fun restoreSessionApps(context: Context): QuarantineReport {
        if (!ShizukuBridge.isReady()) return QuarantineReport(false, "Shizuku Not Connected", "Connect Shizuku first.")

        val suspended = QuarantineStore.getSessionSuspended(context)
        val restricted = QuarantineStore.getSessionRestricted(context)
        val all = (suspended + restricted).filter { SAFE_PKG_REGEX.matches(it) }

        if (all.isEmpty()) {
            return QuarantineReport(true, "Session Clean", "No session apps needed restoring.")
        }

        val script = buildString {
            for (pkg in all) {
                if (pkg in suspended) appendLine("pm unsuspend --user 0 $pkg 2>/dev/null")
                appendLine("cmd appops reset --user 0 $pkg 2>/dev/null")
                appendLine("am set-standby-bucket $pkg active 2>/dev/null")
            }
        }
        ShizukuBridge.runCommand(script, 25)
        QuarantineStore.setSessionSuspended(context, emptySet())
        QuarantineStore.setSessionRestricted(context, emptySet())

        return QuarantineReport(
            ok = true,
            title = "Restored ${all.size} Session Apps",
            details = all.joinToString("\n")
        )
    }

    private fun getCurrentImePackage(context: Context): String? = try {
        val ime = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ime?.substringBefore('/')?.takeIf { SAFE_PKG_REGEX.matches(it) }
    } catch (_: Throwable) {
        null
    }

    private fun getAppInfoSafe(pm: PackageManager, pkg: String): ApplicationInfo? = try {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(pkg, 0)
    } catch (_: Throwable) {
        null
    }
}
