package com.victor.dspwake.qualcomm;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.hardware.soundtrigger.SoundTrigger;
import android.media.permission.Identity;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.service.voice.HotwordDetectedResult;
import android.service.voice.HotwordDetectionServiceFailure;
import android.service.voice.HotwordRejectedResult;
import android.service.voice.SoundTriggerFailure;
import android.service.voice.VisualQueryDetectionServiceFailure;

import com.android.internal.app.IHotwordRecognitionStatusCallback;
import com.android.internal.app.IVoiceInteractionManagerService;
import com.android.internal.app.IVoiceInteractionSoundTriggerSession;
import com.android.internal.infra.AndroidFuture;
import com.victor.dspwake.internal.Assistant;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/**
 * Qualcomm engine. The library's Shizuku service starts it with `am instrument`, so it runs in
 * the host app's process with a UiAutomation connection, through which it adopts the shell's
 * permissions. It then makes the app the assistant (voice interaction service), the only role
 * Android lets register keyphrase models and load them on the DSP, and keeps it while listening.
 *
 * Stop order matters: stop recognition, give the assistant back while the session is still
 * attached (Android unloads our models through it), never call session.detach(). The session's
 * client token belongs to the Shizuku service so the app dying cannot detach it.
 */
public class QualcommEngine extends Instrumentation {
    static final UUID QCOM_SVA = UUID.fromString("68ab2d40-e860-11e3-95ef-0002a5d5c51b");
    static final String LOCALE = "es-ES";

    interface Host {
        IBinder sessionToken();
        void onReady(QualcommEngine e);
        void onStopped();
        void onDetected(int chipId, int confidence);
        void log(String msg);
    }

    static volatile QualcommEngine instance;
    /** Set by QualcommBackend in the same process. */
    static volatile Host host;

    private final CountDownLatch stop = new CountDownLatch(1);
    private final Map<Integer, Callback> listening = new HashMap<>();
    private UiAutomation ua;
    private String pkg;
    private IVoiceInteractionManagerService vims;
    private IVoiceInteractionSoundTriggerSession session;
    volatile boolean ready;

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        instance = this;
        start();
    }

    @Override
    public void onStart() {
        pkg = getTargetContext().getPackageName();
        long hostWait = SystemClock.uptimeMillis() + 10000;
        while (host == null && SystemClock.uptimeMillis() < hostWait) SystemClock.sleep(100); // app class init
        ua = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        try {
            if (host == null) throw new IllegalStateException("la app no ha inicializado DspWake");
            ua.adoptShellPermissionIdentity();
            log("Haciéndome asistente…");
            String vis = pkg + "/com.victor.dspwake.internal.DspWakeVis";
            sh("cmd role add-role-holder --user 0 android.app.role.ASSISTANT " + pkg + " 0");
            sh("settings put secure voice_interaction_service " + vis);
            vims = IVoiceInteractionManagerService.Stub.asInterface(ServiceManager.getService("voiceinteraction"));
            long deadline = SystemClock.uptimeMillis() + 15000;
            while (true) { // wait until Android has switched the assistant to us
                try { vims.getKeyphraseSoundModel(1, LOCALE); break; }
                catch (SecurityException e) { if (SystemClock.uptimeMillis() > deadline) throw e; SystemClock.sleep(250); }
            }
            Identity id = new Identity();
            id.uid = android.os.Process.myUid();
            id.pid = android.os.Process.myPid();
            id.packageName = pkg;
            SoundTrigger.ModuleProperties dsp = null;
            for (SoundTrigger.ModuleProperties m : vims.listModuleProperties(id))
                if (!"injection".equals(m.getSupportedModelArch())) dsp = m;
            if (dsp == null) throw new IllegalStateException("no hay chip Sound Trigger");
            IBinder token = host.sessionToken();
            if (token == null) throw new IllegalStateException("sin servicio de Shizuku");
            session = vims.createSoundTriggerSessionAsOriginator(id, token, dsp);
            ready = true;
            host.onReady(this);
            stop.await();
        } catch (Throwable t) {
            log("Error del motor: " + t.getMessage());
        }
        ready = false;
        synchronized (this) {
            for (Map.Entry<Integer, Callback> e : listening.entrySet())
                try { session.stopRecognition(e.getKey(), e.getValue()); } catch (Throwable ignored) {}
            listening.clear();
        }
        restoreAssistant();
        try { ua.dropShellPermissionIdentity(); } catch (Throwable ignored) {}
        instance = null;
        if (host != null) host.onStopped();
        finish(0, new Bundle());
    }

    void shutdown() { stop.countDown(); }

    private void restoreAssistant() {
        String prev = Assistant.previous(pkg, sh("cat " + Assistant.prevFile(pkg)));
        if (prev.isEmpty()) sh("cmd role remove-role-holder --user 0 android.app.role.ASSISTANT " + pkg + " 0");
        else sh("cmd role add-role-holder --user 0 android.app.role.ASSISTANT " + prev + " 0");
        SystemClock.sleep(1500);
        sh("settings delete secure voice_interaction_service");
        SystemClock.sleep(1500); // Android unloads our models through the still-attached session
    }

    // ------------------------------------------------------------ words

    synchronized boolean isListening(int chipId) { return listening.containsKey(chipId); }

    /** Stores a chip model in the system keyphrase database (we are the assistant). */
    String register(int chipId, String name, byte[] model) {
        if (!ready) return "No está escuchando";
        try {
            stopWord(chipId);
            SoundTrigger.KeyphraseSoundModel m = new SoundTrigger.KeyphraseSoundModel(
                    UUID.nameUUIDFromBytes((pkg + "-" + chipId).getBytes(StandardCharsets.UTF_8)), QCOM_SVA, model,
                    new SoundTrigger.Keyphrase[]{new SoundTrigger.Keyphrase(chipId, 1, Locale.forLanguageTag(LOCALE), name, new int[]{0})}, 1);
            int r = vims.updateKeyphraseSoundModel(m);
            return r == 0 ? null : "updateKeyphraseSoundModel devolvió " + r;
        } catch (Exception e) {
            return e.toString();
        }
    }

    String unregister(int chipId) {
        stopWord(chipId);
        try { vims.deleteKeyphraseSoundModel(chipId, LOCALE); return null; } catch (Exception e) { return e.toString(); }
    }

    String startWord(int chipId, int threshold) {
        if (!ready) return "No está escuchando";
        Callback cb = new Callback(chipId, threshold);
        try {
            int r = session.startRecognition(chipId, LOCALE, cb, config(chipId, threshold), true);
            if (r != 0) return "startRecognition devolvió " + r;
            synchronized (this) { listening.put(chipId, cb); }
            return null;
        } catch (Exception e) {
            return e.toString();
        }
    }

    synchronized void stopWord(int chipId) {
        Callback cb = listening.remove(chipId);
        if (cb != null) try { session.stopRecognition(chipId, cb); } catch (Exception ignored) {}
    }

    /**
     * Qualcomm Voice Activation's opaque recognition config: CONFIDENCE_LEVELS then
     * HISTORY_BUFFER_CONFIG, fixed-size zero-padded slots, little-endian
     * (layout from github.com/JPInert/android-dsp-wakeword).
     */
    private static SoundTrigger.RecognitionConfig config(int chipId, int thr) {
        final int KW = 55, MODEL = KW * 10 + 8, INFO = MODEL * 10 + 8;
        ByteBuffer b = ByteBuffer.allocate(8 + INFO + 8 + 12).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0).putInt(INFO);
        int info = b.position();
        b.putInt(1).putInt(1);       // version, model count
        b.putInt(1).putInt(1);       // first-stage model, 1 keyword
        b.put((byte) thr).putInt(0); // keyword level, 0 users
        b.position(info + INFO);
        b.putInt(1).putInt(12).putInt(2).putInt(2000).putInt(1000); // history buffer v2: 2000 ms, preroll 1000 ms
        return new SoundTrigger.RecognitionConfig(false, false,
                new SoundTrigger.KeyphraseRecognitionExtra[]{
                        new SoundTrigger.KeyphraseRecognitionExtra(chipId, 1, thr, new SoundTrigger.ConfidenceLevel[0])},
                b.array());
    }

    private final class Callback extends IHotwordRecognitionStatusCallback.Stub {
        final int chipId, threshold;
        Callback(int chipId, int threshold) { this.chipId = chipId; this.threshold = threshold; }

        @Override public void onKeyphraseDetected(SoundTrigger.KeyphraseRecognitionEvent e, HotwordDetectedResult r) {
            int conf = e.keyphraseExtras != null && e.keyphraseExtras.length > 0 ? e.keyphraseExtras[0].getCoarseConfidenceLevel() : -1;
            if (host != null) host.onDetected(chipId, conf);
            // The DSP stops after each trigger: re-arm, like the assistant does.
            new Thread(() -> {
                SystemClock.sleep(300);
                synchronized (QualcommEngine.this) {
                    if (listening.get(chipId) != this) return;
                    try { session.startRecognition(chipId, LOCALE, this, config(chipId, threshold), true); }
                    catch (Exception ex) { log("No se pudo rearmar la palabra " + chipId + ": " + ex.getMessage()); }
                }
            }).start();
        }
        @Override public void onRecognitionPaused() { log("En pausa: otra app usa el micrófono"); }
        @Override public void onRecognitionResumed() { log("Reanudado"); }
        @Override public void onSoundTriggerFailure(SoundTriggerFailure f) { log("Fallo del chip: " + f); }
        @Override public void onKeyphraseDetectedFromExternalSource(HotwordDetectedResult r) {}
        @Override public void onGenericSoundTriggerDetected(SoundTrigger.GenericRecognitionEvent e) {}
        @Override public void onRejected(HotwordRejectedResult r) {}
        @Override public void onHotwordDetectionServiceFailure(HotwordDetectionServiceFailure f) {}
        @Override public void onVisualQueryDetectionServiceFailure(VisualQueryDetectionServiceFailure f) {}
        @Override public void onUnknownFailure(String m) {}
        @Override public void onStatusReported(int s) {}
        @Override public void onProcessRestarted() {}
        @Override public void onOpenFile(String f, AndroidFuture fut) {}
    }

    private static void log(String m) { if (host != null) host.log(m); }

    /** Runs a command as the shell through UiAutomation (split on spaces, no quoting). */
    private String sh(String cmd) {
        ParcelFileDescriptor pfd = ua.executeShellCommand(cmd);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (InputStream in = new FileInputStream(pfd.getFileDescriptor())) {
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        } catch (Exception ignored) {
        } finally {
            try { pfd.close(); } catch (Exception ignored) {}
        }
        return bo.toString();
    }
}
