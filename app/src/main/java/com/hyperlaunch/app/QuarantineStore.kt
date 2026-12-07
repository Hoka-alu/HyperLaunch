package com.hyperlaunch.app

import android.content.Context

object QuarantineStore {

    private const val PREFS = "hyperlaunch_quarantine"
    private const val KEY_BLOAT = "bloat_suspended"
    private const val KEY_SESSION = "session_suspended"
    private const val KEY_RESTRICTED = "session_restricted"
    private const val KEY_SYS_TUNE = "system_tune_enabled"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getBloatSuspended(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_BLOAT, emptySet())?.toSet() ?: emptySet()

    fun setBloatSuspended(context: Context, pkgs: Set<String>) {
        prefs(context).edit().putStringSet(KEY_BLOAT, HashSet(pkgs)).apply()
    }

    fun getSessionSuspended(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_SESSION, emptySet())?.toSet() ?: emptySet()

    fun setSessionSuspended(context: Context, pkgs: Set<String>) {
        prefs(context).edit().putStringSet(KEY_SESSION, HashSet(pkgs)).apply()
    }

    fun getSessionRestricted(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_RESTRICTED, emptySet())?.toSet() ?: emptySet()

    fun setSessionRestricted(context: Context, pkgs: Set<String>) {
        prefs(context).edit().putStringSet(KEY_RESTRICTED, HashSet(pkgs)).apply()
    }

    fun isSystemTuneEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SYS_TUNE, false)

    fun setSystemTuneEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SYS_TUNE, enabled).apply()
    }
}
