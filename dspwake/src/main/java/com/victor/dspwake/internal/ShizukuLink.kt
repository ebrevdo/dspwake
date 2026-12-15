package com.victor.dspwake.internal

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku

/** App side of the connection to [ShellService], the library's Shizuku user service. */
internal object ShizukuLink {
    @Volatile var binder: IBinder? = null
        private set
    private var ctx: Context? = null
    private val waiters = Object()

    fun init(c: Context) { if (ctx == null) ctx = c.applicationContext }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            binder = b?.takeIf { it.pingBinder() }
            synchronized(waiters) { waiters.notifyAll() }
        }
        override fun onServiceDisconnected(n: ComponentName?) { binder = null }
    }

    fun running() = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
    fun granted() = running() && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
    fun requestPermission() { runCatching { Shizuku.requestPermission(4711) } }

    fun bind() {
        val c = ctx ?: return
        if (!granted() || binder?.pingBinder() == true) return
        // Version = install time: a reinstalled app gets a fresh daemon with the new code.
        val version = runCatching { (c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime / 1000).toInt() }.getOrDefault(1)
        val args = Shizuku.UserServiceArgs(ComponentName(c.packageName, ShellService::class.java.name))
            .daemon(true).processNameSuffix("dspwake").debuggable(false).version(version)
        runCatching { Shizuku.bindUserService(args, conn) }
    }

    /** Binds if needed and waits up to [ms] for the service. */
    fun await(ms: Long = 8000): IBinder? {
        binder?.takeIf { it.pingBinder() }?.let { return it }
        bind()
        val end = System.currentTimeMillis() + ms
        synchronized(waiters) {
            while (binder == null && System.currentTimeMillis() < end) waiters.wait(250)
        }
        return binder
    }

    /** Runs a command as the shell user. Null if Shizuku is not available. */
    fun shell(cmd: String): String? = await()?.let { runCatching { ShellService.shell(it, cmd) }.getOrNull() }
}
