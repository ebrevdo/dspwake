package com.victor.dspwake.qualcomm;

import com.qualcomm.listen.ListenAdapter;
import com.qualcomm.listen.ListenTypes;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;

/**
 * Qualcomm model building. Runs as the shell through Shizuku, each step in a throwaway process
 * (a native failure only kills that process):
 *
 *  probe
 *      Loads the system's liblistenjni.qti.so. Prints RESULT ok if it loads.
 *  udk <default.lm> <keyword> <out> <pcm>...
 *      Builds a user-defined keyword (UDK) model from 5 recordings with liblistenjni.qti.so.
 *      Needs BOOTCLASSPATH=$BOOTCLASSPATH:<apk> (not CLASSPATH): classes on the boot class path
 *      link native code in the default namespace, which can reach libdl_android.so.
 *  extract <in> <out>
 *      Extracts the SVA first stage directly from an SML v3 model.
 *  chip <libDir> <in> <out>
 *      Repacks the UDK model into the first-stage model the Sound Trigger HAL loads, using
 *      Qualcomm Voice Assist's own codec. Needs CLASSPATH=<codec.dex>:<apk>.
 *
 * Output lines: RESULT ok | RESULT error <message>, SCORE <n>.
 * Approach and clip format from github.com/JPInert/android-dsp-wakeword.
 */
public class QualcommTool {
    private static void loadListen() {
        ListenRuntime runtime = android.os.Process.is64Bit() ? ListenRuntime.ARM64 : ListenRuntime.ARM32;
        System.load(runtime.getJni());
    }

    public static void main(String[] a) {
        try {
            switch (a[0]) {
                case "probe": probe(); break;
                case "udk": udk(a); break;
                case "extract":
                    byte[] model = Files.readAllBytes(new File(a[1]).toPath());
                    Files.write(new File(a[2]).toPath(), FirstStage.extract(model));
                    System.out.println("RESULT ok");
                    break;
                case "chip": chip(a); break;
                default: System.out.println("RESULT error comando desconocido");
            }
        } catch (Throwable t) {
            System.out.println("RESULT error " + t);
        }
    }

    /**
     * Checks, as the shell, everything this backend relies on. Each check prints
     * "CHECK name|ok or fail|detail"; the library loads last (RESULT).
     */
    static void probe() {
        check("API oculta: IVoiceInteractionManagerService", () -> {
            Class<?> c = Class.forName("com.android.internal.app.IVoiceInteractionManagerService");
            c.getMethod("createSoundTriggerSessionAsOriginator", Class.forName("android.media.permission.Identity"),
                    android.os.IBinder.class, Class.forName("android.hardware.soundtrigger.SoundTrigger$ModuleProperties"));
            c.getMethod("updateKeyphraseSoundModel", Class.forName("android.hardware.soundtrigger.SoundTrigger$KeyphraseSoundModel"));
            return "createSoundTriggerSessionAsOriginator, updateKeyphraseSoundModel";
        });
        check("API oculta: IVoiceInteractionSoundTriggerSession", () -> {
            Class<?> c = Class.forName("com.android.internal.app.IVoiceInteractionSoundTriggerSession");
            c.getMethod("startRecognition", int.class, String.class, Class.forName("com.android.internal.app.IHotwordRecognitionStatusCallback"),
                    Class.forName("android.hardware.soundtrigger.SoundTrigger$RecognitionConfig"), boolean.class);
            return "startRecognition(id, locale, callback, config, battery)";
        });
        check("Servicio voiceinteraction", () -> {
            if (android.os.ServiceManager.getService("voiceinteraction") == null) throw new IllegalStateException("no existe");
            return "presente";
        });
        check("Chip Sound Trigger de Qualcomm", () -> {
            String out = new String(new ProcessBuilder("sh", "-c", "dumpsys soundtrigger_middleware | grep -m1 -i qualcomm; " +
                    "service list | grep -c ISoundTriggerHw").redirectErrorStream(true).start().getInputStream().readAllBytes());
            if (!out.toLowerCase().contains("qualcomm") && out.trim().endsWith("0")) throw new IllegalStateException("no hay HAL Sound Trigger");
            return out.toLowerCase().contains("qualcomm") ? "HAL de Qualcomm" : "HAL Sound Trigger presente";
        });
        check("Permisos del shell", () -> {
            String out = new String(new ProcessBuilder("sh", "-c", "dumpsys package com.android.shell | grep -cE " +
                    "'(CAPTURE_AUDIO_HOTWORD|MANAGE_VOICE_KEYPHRASES|MANAGE_ROLE_HOLDERS): granted=true'")
                    .redirectErrorStream(true).start().getInputStream().readAllBytes()).trim();
            if (Integer.parseInt(out) < 3) throw new IllegalStateException("faltan permisos de sistema");
            return "CAPTURE_AUDIO_HOTWORD, MANAGE_VOICE_KEYPHRASES, MANAGE_ROLE_HOLDERS";
        });
        loadListen();
        System.out.println("RESULT ok");
    }

    interface Probe { String run() throws Throwable; }

    static void check(String name, Probe p) {
        try { System.out.println("CHECK " + name + "|ok|" + p.run()); }
        catch (Throwable t) { System.out.println("CHECK " + name + "|fail|" + t); }
    }

    static void udk(String[] a) throws Exception {
        loadListen();
        ByteBuffer lm = ByteBuffer.wrap(Files.readAllBytes(new File(a[1]).toPath()));
        String kw = a[2];
        int n = a.length - 4;
        ShortBuffer[] recs = new ShortBuffer[n];
        for (int i = 0; i < n; i++) recs[i] = ShortBuffer.wrap(prepare(read(a[4 + i])));
        int size = ListenAdapter.getUdkSmSize(kw, "user", recs, lm);
        if (size <= 0) {
            System.out.println("RESULT error " + (size == -25 ? "Qualcomm no oye voz clara en alguna grabación" : "tamaño " + size));
            return;
        }
        for (ShortBuffer r : recs) r.rewind();
        lm.rewind();
        ByteBuffer out = ByteBuffer.allocate(size);
        ListenTypes.ConfidenceData conf = new ListenTypes.ConfidenceData();
        int st = ListenAdapter.createUdkSm(kw, "user", recs, lm, out, conf);
        if (st != 0) { System.out.println("RESULT error createUdkSm " + st); return; }
        int len = out.position() > 0 ? out.position() : out.capacity();
        Files.write(new File(a[3]).toPath(), java.util.Arrays.copyOf(out.array(), len));
        System.out.println("SCORE " + conf.userMatch);
        System.out.println("RESULT ok");
    }

    static void chip(String[] a) throws Exception {
        for (String l : new String[]{"libtensorflowlite_c.so", "libVoiceSdk.so", "libeai_floating.so", "libqvasml.so",
                "libqvapdk.so", "libqvapdkxs.so", "libqvauv.so", "libqvajni.so"})
            System.load(a[1] + "/" + l);
        byte[] raw = Files.readAllBytes(new File(a[2]).toPath());
        ByteBuffer in = ByteBuffer.allocateDirect(raw.length);
        in.put(raw).rewind();
        Class<?> big = Class.forName("com.quicinc.voice.activation.soundmodel.BigSoundModel");
        Class<?> codec = Class.forName("com.quicinc.voice.activation.soundmodel.SoundModelCodec");
        Object bsm = big.getConstructor().newInstance();
        int q = (int) codec.getMethod("query", ByteBuffer.class, big).invoke(null, in, bsm);
        if (q != 0) { System.out.println("RESULT error query " + q); return; }
        int size = (int) codec.getMethod("getByteBufferSize", big).invoke(null, bsm);
        ByteBuffer out = ByteBuffer.allocateDirect(size);
        int c = (int) codec.getMethod("createFirstStageSM", big, ByteBuffer.class).invoke(null, bsm, out);
        if (c != 0) { System.out.println("RESULT error createFirstStageSM " + c); return; }
        byte[] b = new byte[size];
        out.rewind();
        out.get(b);
        Files.write(new File(a[3]).toPath(), b);
        System.out.println("RESULT ok");
    }

    static short[] read(String path) throws Exception {
        byte[] b = Files.readAllBytes(new File(path).toPath());
        short[] s = new short[b.length / 2];
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s);
        return s;
    }

    /**
     * Clip format the UDK creator accepts (else status 14, "no speech"): ~2.1 s centred on the
     * loudest 20 ms frame, not noise-gated, peak-normalised to half scale, 0.5 s of silence each side.
     */
    static short[] prepare(short[] x) {
        final int RATE = 16000, FRAME = RATE / 50, HALF = (int) (1.05 * RATE), PAD = RATE / 2;
        int best = 0;
        double bestE = -1;
        for (int f = 0; f < x.length / FRAME; f++) {
            double e = 0;
            for (int i = 0; i < FRAME; i++) { double v = x[f * FRAME + i]; e += v * v; }
            if (e > bestE) { bestE = e; best = f; }
        }
        int c = best * FRAME + FRAME / 2;
        double[] seg = new double[2 * HALF];
        double peak = 1;
        for (int i = 0; i < seg.length; i++) {
            int j = c - HALF + i;
            seg[i] = j >= 0 && j < x.length ? x[j] : 0;
            peak = Math.max(peak, Math.abs(seg[i]));
        }
        short[] out = new short[PAD + seg.length + PAD];
        double k = 0.5 * 32767 / peak;
        for (int i = 0; i < seg.length; i++) out[PAD + i] = (short) Math.round(seg[i] * k);
        return out;
    }
}
