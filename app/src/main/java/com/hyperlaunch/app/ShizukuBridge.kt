package com.hyperlaunch.app

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArraySet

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
    private var cachedUid: Int = 2000

    @Volatile
    private var bindingStartedAtMs: Long = 0L

    @Volatile
    private var listenersRegistered = false

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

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
            bindingStartedAtMs = 0L
            if (service != null && service.pingBinder()) {
                val svc = IShellService.Stub.asInterface(service)
                shellService = svc
                Thread {
                    try {
                        cachedUid = svc.uid
                    } catch (_: Throwable) {
                    }
                    notifyListeners()
                }.start()
            } else {
                notifyListeners()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindingStartedAtMs = 0L
            shellService = null
            notifyListeners()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        ensureServiceBound()
        notifyListeners()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        bindingStartedAtMs = 0L
        shellService = null
        notifyListeners()
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            ensureServiceBound()
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try {
                l.invoke()
            } catch (_: Throwable) {
            }
        }
    }

    fun init(listener: () -> Unit) {
        listeners.add(listener)
        ensureInitialized()
        ensureServiceBound()
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun release() {
        listeners.clear()
    }

    @Synchronized
    private fun ensureInitialized() {
        if (listenersRegistered) return
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionListener)
            listenersRegistered = true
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
            val now = System.currentTimeMillis()
            if (bindingStartedAtMs != 0L && now - bindingStartedAtMs < 4000L) return
            bindingStartedAtMs = now
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (_: Throwable) {
            bindingStartedAtMs = 0L
        }
    }

    fun awaitReady(maxWaitMs: Long = 3000L): Boolean {
        if (isReady()) return true
        ensureInitialized()
        ensureServiceBound()
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            if (isReady()) return true
            try {
                Thread.sleep(150L)
            } catch (_: Throwable) {
                break
            }
        }
        return isReady()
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

    fun getUid(): Int = if (isReady()) cachedUid else -1

    fun runCommand(command: String): String? = runCommand(command, 12)

    fun runCommand(command: String, timeoutSec: Int): String? {
        val svc = shellService ?: return null
        return try {
            svc.runCommandWithTimeout(command, timeoutSec)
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
