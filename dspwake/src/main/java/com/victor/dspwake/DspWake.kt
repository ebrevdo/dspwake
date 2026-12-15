package com.victor.dspwake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.victor.dspwake.internal.ShizukuLink
import com.victor.dspwake.qualcomm.QualcommBackend

/**
 * Entry point.
 *
 * ```
 * val report = DspWake.probe(context)            // what hardware is this, what works
 * val engine = DspWake.engine(context) ?: return // backend for this device, or null
 * engine.addListener(listener)
 * ```
 */
object DspWake {
    /** Backends, tried in order. Add new platforms here. */
    private val backends: List<Backend> = listOf(QualcommBackend)

    /** A hardware backend: decides if it can drive the device and creates its engine. */
    internal interface Backend {
        val id: String
        val platform: Platform
        /** Detailed checks; must not throw and must not change anything on the device. */
        fun checks(ctx: Context): List<Check>
        fun create(ctx: Context): WakeWordEngine
    }

    private var engine: WakeWordEngine? = null
    private val listeners = mutableSetOf<WakeWordListener>()

    /** Detects the SoC and runs the checks of the matching backend. Safe to call anytime. */
    @JvmStatic
    fun probe(ctx: Context): DeviceReport {
        ShizukuLink.init(ctx)
        val man = Build.SOC_MANUFACTURER
        val model = Build.SOC_MODEL
        val platform = platformOf(man, model)
        val common = listOf(
            Check("Procesador", true, "$man $model (${platform.label})"),
            Check("Android", Build.VERSION.SDK_INT >= 31, "API ${Build.VERSION.SDK_INT} (mínimo 31)"),
        )
        val backend = backends.firstOrNull { it.platform == platform }
        if (backend == null) {
            return DeviceReport(platform, man, model, Build.VERSION.SDK_INT, common, null,
                "${platform.label}: todavía no hay implementación para esta plataforma")
        }
        val checks = runCatching { backend.checks(ctx) }.getOrElse { listOf(Check("Comprobación", false, it.toString())) }
        // A check that is "unknown" (null) does not block: e.g. it needs Shizuku to be verified.
        val ok = Build.VERSION.SDK_INT >= 31 && checks.none { it.ok == false }
        val summary = if (ok) "Compatible con ${backend.id}" else
            "No compatible: " + checks.filter { it.ok == false }.joinToString("; ") { it.name }
        return DeviceReport(platform, man, model, Build.VERSION.SDK_INT, common + checks, if (ok) backend.id else null, summary)
    }

    /** The engine for this device (one per process), or null if the device is not supported. */
    @JvmStatic
    @Synchronized
    fun engine(ctx: Context): WakeWordEngine? {
        engine?.let { return it }
        // Cheap selection by SoC; the detailed checks are in probe() and in requirements().
        val platform = platformOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL)
        if (Build.VERSION.SDK_INT < 31) return null
        val backend = backends.firstOrNull { it.platform == platform } ?: return null
        return backend.create(ctx.applicationContext).also { engine = it }
    }

    @JvmStatic fun addListener(l: WakeWordListener) = synchronized(listeners) { listeners += l }
    @JvmStatic fun removeListener(l: WakeWordListener) = synchronized(listeners) { listeners -= l }

    internal fun emit(block: (WakeWordListener) -> Unit) {
        val ls = synchronized(listeners) { listeners.toList() }
        ls.forEach { runCatching { block(it) } }
    }

    internal fun log(msg: String) {
        android.util.Log.i("DspWake", msg)
        emit { it.onLog(msg) }
    }

    /** Shizuku state, for backends that need it ([Capabilities.needsShizuku]). */
    object Shizuku {
        @JvmStatic fun running() = ShizukuLink.running()
        @JvmStatic fun granted() = ShizukuLink.granted()
        @JvmStatic fun requestPermission() = ShizukuLink.requestPermission()
        /** Connects to the library's Shizuku service. Call when Shizuku is granted. */
        @JvmStatic fun connect() = ShizukuLink.bind()
        @JvmStatic fun connected() = ShizukuLink.binder != null
        /** Runs a shell command with Shizuku's privileges (blocking). Null if not connected. */
        @JvmStatic fun run(command: String): String? = ShizukuLink.shell(command)
    }

    internal fun platformOf(man: String, model: String): Platform {
        val m = "$man $model ${Build.HARDWARE} ${Build.BOARD}".lowercase()
        return when {
            "qti" in m || "qualcomm" in m || Regex("\\bsm\\d{4}").containsMatchIn(m) || "qcom" in m -> Platform.QUALCOMM
            "google" in m || "tensor" in m || Regex("\\bgs\\d{3}\\b|\\bzuma|\\blaguna").containsMatchIn(m) -> Platform.GOOGLE_TENSOR
            "samsung" in m || "exynos" in m || Regex("\\bs5e\\d{4}").containsMatchIn(m) -> Platform.SAMSUNG_EXYNOS
            "mediatek" in m || Regex("\\bmt\\d{4}").containsMatchIn(m) -> Platform.MEDIATEK
            "unisoc" in m || "spreadtrum" in m -> Platform.UNISOC
            else -> Platform.OTHER
        }
    }
}

/** Records one utterance of a wake word for training (16 kHz mono PCM). Needs RECORD_AUDIO. */
object AudioCapture {
    const val SAMPLE_RATE = 16000

    /**
     * Waits up to 4 s for speech and stops after ~0.6 s of silence (max 4 s of speech).
     * [level] receives 0..1 for a VU meter. Returns null if no speech was heard. Blocking.
     */
    @JvmStatic
    @SuppressLint("MissingPermission")
    fun recordUtterance(level: (Float) -> Unit = {}): ShortArray? {
        val sr = SAMPLE_RATE
        val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, sr))
        val out = ArrayList<Short>()
        val frame = ShortArray(160)
        var noise = 0.0; var frames = 0; var speech = 0; var silence = 0
        try {
            rec.startRecording()
            while (frames < 600) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) break
                frames++
                var e = 0.0
                for (i in 0 until n) e += frame[i].toDouble() * frame[i]
                val rms = Math.sqrt(e / n)
                level((rms / 6000).toFloat().coerceIn(0f, 1f))
                if (frames <= 20) { noise += rms / 20; continue } // first 200 ms: noise floor
                val loud = rms > maxOf(noise * 3, 300.0)
                if (speech == 0 && !loud) { if (frames > 400) break; continue }
                for (i in 0 until n) out.add(frame[i])
                if (loud) { speech++; silence = 0 } else silence++
                if (speech >= 15 && silence >= 60) break
                if (out.size > sr * 4) break
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            level(0f)
        }
        return if (speech >= 15) out.toShortArray() else null
    }
}
