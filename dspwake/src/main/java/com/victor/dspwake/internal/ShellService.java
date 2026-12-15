package com.victor.dspwake.internal;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Shizuku user service: runs as the shell (uid 2000) in a daemon process that outlives the app.
 * Instantiated by Shizuku with the host app's package; it finds it from its own class loader path.
 *
 * - SHELL: runs a command as the shell.
 * - TOKEN: the client token for the Qualcomm engine's sound trigger session. It must live here,
 *   not in the app: if the token's process dies, Android detaches the session but keeps it listed,
 *   and the next assistant change crashes system_server ("SoundTriggerHelper has been detached").
 * - START: launches an instrumentation (the engine) and, when it ends for any reason, gives the
 *   assistant role back.
 * A watchdog also gives the role back if the app holds it with no engine running.
 *
 * Hand-written binder protocol (no AIDL needed).
 */
public class ShellService extends Binder {
    static final String DESCRIPTOR = "com.victor.dspwake.IShell";
    static final int TX_SHELL = 1, TX_TOKEN = 2, TX_START = 3, TX_RUNNING = 4;
    static final int TX_DESTROY = 16777115; // Shizuku's destroy()

    private final Binder sessionToken = new Binder();
    private final String pkg;
    private volatile Process engine;
    private volatile String engineComponent;

    /** Shizuku 13 passes the host app's context when this constructor exists. */
    public ShellService(android.content.Context ctx) { this(ctx != null ? ctx.getPackageName() : hostPackage()); }

    public ShellService() { this(hostPackage()); }

    private ShellService(String hostPkg) {
        pkg = hostPkg;
        Thread w = new Thread(() -> {
            while (true) {
                if (engine == null && Assistant.isHolder(pkg) && !instrumentationAlive()) Assistant.restore(pkg);
                try { Thread.sleep(10000); } catch (InterruptedException e) { return; }
            }
        }, "dspwake-watchdog");
        w.setDaemon(true);
        w.start();
    }

    /** "/data/app/~~x/<pkg>-y/base.apk" -> <pkg>. */
    private static String hostPackage() {
        String cp = System.getProperty("java.class.path", "") + ":" + ShellService.class.getClassLoader();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/data/app/(?:[^/]+/)?([A-Za-z0-9_.]+)-[^/]+/base\\.apk").matcher(cp);
        return m.find() ? m.group(1) : "";
    }

    private boolean instrumentationAlive() {
        return exec("dumpsys activity processes " + pkg + " | grep -c 'Active instrumentation\\|mInstr=ActiveInstrumentation'").trim().matches("[1-9].*");
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
        if (code == TX_DESTROY) { System.exit(0); return true; }
        if (code < TX_SHELL || code > TX_RUNNING) return super.onTransact(code, data, reply, flags);
        data.enforceInterface(DESCRIPTOR);
        reply.writeNoException();
        switch (code) {
            case TX_SHELL: reply.writeString(exec(data.readString())); break;
            case TX_TOKEN: reply.writeStrongBinder(sessionToken); break;
            case TX_START: reply.writeString(startInstrumentation(data.readString())); break;
            default: reply.writeInt(engine != null ? 1 : 0); break;
        }
        return true;
    }

    private synchronized String startInstrumentation(String component) {
        if (engine != null) return "Ya está en marcha";
        Assistant.savePrevious(pkg);
        try {
            Process p = new ProcessBuilder("sh", "-c", "exec am instrument -w -r --no-hidden-api-checks " + component)
                    .redirectErrorStream(true).start();
            p.getOutputStream().close();
            engine = p;
            engineComponent = component;
            new Thread(() -> {
                try (InputStream in = p.getInputStream()) { while (in.read(new byte[4096]) > 0) { /* drain */ } }
                catch (Exception ignored) {}
                try { p.waitFor(); } catch (InterruptedException ignored) {}
                synchronized (ShellService.this) { engine = null; }
                // The engine normally hands the role back itself; this covers crashes.
                if (Assistant.isHolder(pkg)) Assistant.restore(pkg);
                // The instrumentation killed the app: bring its UI back.
                exec("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1");
            }, "dspwake-engine").start();
            return null;
        } catch (Exception e) {
            return e.toString();
        }
    }

    static String exec(String cmd) {
        try {
            Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            p.getOutputStream().close();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            try (InputStream in = p.getInputStream()) { while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); }
            p.waitFor();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "exec error: " + e;
        }
    }

    // ------------------------------------------------------------ client side (in the app)

    public static String shell(IBinder b, String cmd) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try { d.writeInterfaceToken(DESCRIPTOR); d.writeString(cmd); b.transact(TX_SHELL, d, r, 0); r.readException(); return r.readString(); }
        finally { d.recycle(); r.recycle(); }
    }

    public static IBinder token(IBinder b) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try { d.writeInterfaceToken(DESCRIPTOR); b.transact(TX_TOKEN, d, r, 0); r.readException(); return r.readStrongBinder(); }
        finally { d.recycle(); r.recycle(); }
    }

    public static String startInstrumentation(IBinder b, String component) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try { d.writeInterfaceToken(DESCRIPTOR); d.writeString(component); b.transact(TX_START, d, r, 0); r.readException(); return r.readString(); }
        finally { d.recycle(); r.recycle(); }
    }

    public static boolean running(IBinder b) throws Exception {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try { d.writeInterfaceToken(DESCRIPTOR); b.transact(TX_RUNNING, d, r, 0); r.readException(); return r.readInt() == 1; }
        finally { d.recycle(); r.recycle(); }
    }
}
