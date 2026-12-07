package com.hyperlaunch.app

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    CONNECTING,
    READY
}

object ShizukuBridge {

    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val REQ_CODE = 2000

    @Volatile
    private var shellService: IShellService? = null

    @Volatile
    private var isBinding = false

    private var onStateChanged: (() -> Unit)? = null

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, ShellUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shell")
        .tag("hyperlaunch_shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isBinding = false
            if (service != null && service.pingBinder()) {
                shellService = IShellService.Stub.asInterface(service)
            }
            onStateChanged?.invoke()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBinding = false
            shellService = null
            onStateChanged?.invoke()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        ensureServiceBound()
        onStateChanged?.invoke()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        isBinding = false
        shellService = null
        onStateChanged?.invoke()
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            ensureServiceBound()
        }
        onStateChanged?.invoke()
    }

    fun init(listener: () -> Unit) {
        onStateChanged = listener
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
            ensureServiceBound()
        } catch (_: Throwable) {
        }
    }

    fun release() {
        onStateChanged = null
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionListener)
        } catch (_: Throwable) {
        }
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun getStatus(context: Context): ShizukuStatus {
        if (!isShizukuInstalled(context)) return ShizukuStatus.NOT_INSTALLED
        val alive = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        if (!alive) return ShizukuStatus.NOT_RUNNING
        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        if (!granted) return ShizukuStatus.PERMISSION_REQUIRED
        val svc = shellService
        return if (svc != null && svc.asBinder().pingBinder()) {
            ShizukuStatus.READY
        } else {
            ensureServiceBound()
            ShizukuStatus.CONNECTING
        }
    }

    fun requestPermission() {
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQ_CODE)
            } else {
                ensureServiceBound()
            }
        } catch (_: Throwable) {
        }
    }

    fun ensureServiceBound() {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return
            val existing = shellService
            if (existing != null && existing.asBinder().pingBinder()) return
            if (isBinding) return
            isBinding = true
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (_: Throwable) {
            isBinding = false
        }
    }

    fun isReady(): Boolean {
        val svc = shellService ?: return false
        return try {
            svc.asBinder().pingBinder()
        } catch (_: Throwable) {
            shellService = null
            false
        }
    }

    fun getUid(): Int {
        return try {
            shellService?.uid ?: -1
        } catch (_: Throwable) {
            -1
        }
    }

    fun runCommand(command: String): String? {
        val svc = shellService ?: return null
        return try {
            svc.runCommand(command)
        } catch (t: Throwable) {
            "ERR: ${t.message}"
        }
    }

    fun readFile(path: String): String? {
        val svc = shellService ?: return null
        return try {
            svc.readFile(path)
        } catch (t: Throwable) {
            "ERR: ${t.message}"
        }
    }
}
