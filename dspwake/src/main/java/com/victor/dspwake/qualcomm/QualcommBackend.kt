package com.victor.dspwake.qualcomm

import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.victor.dspwake.Capabilities
import com.victor.dspwake.Check
import com.victor.dspwake.DspWake
import com.victor.dspwake.EngineState
import com.victor.dspwake.Platform
import com.victor.dspwake.Requirement
import com.victor.dspwake.WakeWord
import com.victor.dspwake.WakeWordEngine
import com.victor.dspwake.WakeWordException
import com.victor.dspwake.internal.Assistant
import com.victor.dspwake.internal.ShellService
import com.victor.dspwake.internal.ShizukuLink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Qualcomm Snapdragon backend: Qualcomm SVA user-defined keywords on the Sound Trigger DSP. */
internal object QualcommBackend : DspWake.Backend {
    override val id = "qualcomm-sva-udk"
    override val platform = Platform.QUALCOMM

    override fun checks(ctx: Context): List<Check> {
        ShizukuLink.init(ctx)
        val runtime = ListenRuntime.find() ?: return listOf(
            Check("Librería Qualcomm Listen", false, "Falta liblistenjni.qti.so o su app_process de 32 o 64 bits")
        )
        val out = mutableListOf(Check("Librería Qualcomm Listen", true, runtime.jni))
        val engine = File(runtime.engine)
        out += if (engine.exists()) {
            Check("Motor UDK del DSP", true, engine.path)
        } else {
            Check("Motor UDK del DSP", null, "$engine no visible desde la app")
        }
        if (!ShizukuLink.granted()) {
            out += Check("Shizuku", null, "Sin Shizuku no se pueden comprobar el chip ni las APIs ocultas")
            return out
        }
        // Hidden APIs and the DSP module can only be checked from a shell process.
        val apk = ctx.applicationInfo.sourceDir
        val res = ShizukuLink.shell("BOOTCLASSPATH=\$BOOTCLASSPATH:$apk timeout 30 ${runtime.process} / " +
            "${QualcommTool::class.java.name} probe 2>&1 | grep -E '^(CHECK|RESULT)'")
        if (res == null) {
            out += Check("Shizuku", null, "No se pudo conectar con el servicio de Shizuku")
            return out
        }
        res.lines().filter { it.startsWith("CHECK ") }.forEach { l ->
            val p = l.removePrefix("CHECK ").split("|", limit = 3)
            if (p.size == 3) out += Check(p[0], p[1] == "ok", p[2])
        }
        out += Check("Carga de la librería desde Shizuku", "RESULT ok" in res,
            res.lines().firstOrNull { it.startsWith("RESULT") }?.removePrefix("RESULT ") ?: "sin respuesta")
        return out
    }

    override fun create(ctx: Context): WakeWordEngine = QualcommWakeEngine(ctx)
}

/**
 * The [WakeWordEngine] for Qualcomm. Models are built with Qualcomm's tools as the shell, stored
 * in the app, registered as keyphrases while the app is the assistant and run on the DSP.
 */
internal class QualcommWakeEngine(private val ctx: Context) : WakeWordEngine, QualcommEngine.Host {
    override val id = QualcommBackend.id
    override val displayName = "Qualcomm Snapdragon · SVA (palabras propias)"
    override val capabilities = Capabilities(
        customWords = true, recordingsPerWord = 5, lowPowerDsp = true,
        needsShizuku = true, becomesAssistant = true, restartsAppOnStart = true,
    )

    private val dir = File(ctx.filesDir, "dspwake").apply { mkdirs() }
    private val store = File(dir, "words.json")
    private val prefs = ctx.getSharedPreferences("dspwake", 0)
    @Volatile private var starting = false

    init {
        ShizukuLink.init(ctx)
        QualcommEngine.host = this
    }

    // ------------------------------------------------------------ requirements

    override fun requirements(): List<Requirement> {
        val shizuku = ShizukuLink.granted()
        val missing = QualcommFiles.missing(ctx)
        return listOf(
            Requirement("shizuku", "Shizuku", shizuku,
                if (!ShizukuLink.running()) "Shizuku no está en marcha" else if (!shizuku) "Falta dar permiso a esta app" else "En marcha y con permiso"),
            Requirement("qualcomm.files", "Archivos de Qualcomm", missing.isEmpty(),
                if (missing.isEmpty()) "Incluidos en la librería"
                else "Esta compilación no los incluye (${missing.size} faltan). El desarrollador debe ejecutar scripts/qualcomm/extract-qualcomm-files.sh antes de compilar."),
        )
    }

    // ------------------------------------------------------------ lifecycle

    override val state: EngineState
        get() = when {
            QualcommEngine.instance?.ready == true -> EngineState.LISTENING
            starting || QualcommEngine.instance != null -> EngineState.STARTING
            else -> EngineState.STOPPED
        }

    override fun start(): String? {
        if (state != EngineState.STOPPED) return null
        requirements().firstOrNull { !it.satisfied }?.let { return "${it.title}: ${it.detail}" }
        val b = ShizukuLink.await() ?: return "No se pudo conectar con Shizuku"
        starting = true
        DspWake.emit { it.onStateChanged(EngineState.STARTING) }
        // The instrumentation restarts this process; the engine comes up in the new one.
        val err = runCatching { ShellService.startInstrumentation(b, "${ctx.packageName}/${QualcommEngine::class.java.name}") }
            .getOrElse { it.toString() }
        if (err != null) { starting = false; DspWake.emit { it.onStateChanged(EngineState.STOPPED) } }
        return err
    }

    override fun stop() {
        QualcommEngine.instance?.shutdown()
    }

    // QualcommEngine.Host
    override fun sessionToken(): IBinder? {
        val b = ShizukuLink.await(10000) ?: return null
        return runCatching { ShellService.token(b) }.getOrNull()
    }

    override fun onReady(e: QualcommEngine) {
        starting = false
        prefs.edit().putString("prevAssistant",
            Assistant.previous(ctx.packageName, ShizukuLink.shell("cat ${Assistant.prevFile(ctx.packageName)}"))).apply()
        for (w in load()) {
            val model = modelFile(w.optInt("chipId"))
            if (!model.exists()) continue
            e.register(w.optInt("chipId"), w.optString("name"), model.readBytes())?.let { log("«${w.optString("name")}»: $it") }
            if (w.optBoolean("enabled", true)) startOnDsp(e, w)
        }
        log("Escuchando")
        DspWake.emit { it.onStateChanged(EngineState.LISTENING) }
        // `am instrument` killed the app's UI: bring it back.
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
            runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    override fun onStopped() {
        starting = false
        log("Parado")
        DspWake.emit { it.onStateChanged(EngineState.STOPPED) }
    }

    override fun onDetected(chipId: Int, confidence: Int) {
        val w = words().firstOrNull { it.id == "w$chipId" } ?: return
        DspWake.emit { it.onDetected(w, confidence) }
    }

    override fun log(msg: String) = DspWake.log(msg)

    private fun startOnDsp(e: QualcommEngine, w: JSONObject) {
        e.startWord(w.optInt("chipId"), threshold())?.let { log("«${w.optString("name")}» no se pudo activar: $it") }
    }

    // ------------------------------------------------------------ words

    @Synchronized private fun load(): List<JSONObject> =
        runCatching { JSONArray(store.readText()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }.getOrDefault(emptyList())

    @Synchronized private fun save(list: List<JSONObject>) = store.writeText(JSONArray(list).toString())

    private fun modelFile(chipId: Int) = File(dir, "w$chipId.model")

    private fun JSONObject.toWord() = WakeWord("w${optInt("chipId")}", optString("name"), optBoolean("enabled", true), optInt("quality"))

    override fun words(): List<WakeWord> = load().map { it.toWord() }

    override fun addWord(name: String, recordings: List<ShortArray>, replaceId: String?): WakeWord {
        if (recordings.size != capabilities.recordingsPerWord)
            throw WakeWordException("Hacen falta ${capabilities.recordingsPerWord} grabaciones")
        val words = load()
        val old = replaceId?.let { id -> words.firstOrNull { "w${it.optInt("chipId")}" == id } }
        val chipId = old?.optInt("chipId") ?: ((5100..5999).firstOrNull { c -> words.none { it.optInt("chipId") == c } }
            ?: throw WakeWordException("Demasiadas palabras"))
        val (model, quality) = buildModel(chipId, name, recordings)
        modelFile(chipId).writeBytes(model)
        val entry = JSONObject().put("chipId", chipId).put("name", name).put("enabled", true).put("quality", quality)
        save(words.filter { it.optInt("chipId") != chipId } + entry)
        QualcommEngine.instance?.takeIf { it.ready }?.let { e ->
            e.register(chipId, name, model)?.let { throw WakeWordException(it) }
            startOnDsp(e, entry)
        }
        log("«$name» creada (calidad $quality)")
        return entry.toWord()
    }

    /** Builds the UDK and extracts the first stage as the shell. Returns (chip model, quality). */
    private fun buildModel(chipId: Int, name: String, recordings: List<ShortArray>): Pair<ByteArray, Int> {
        val runtime = ListenRuntime.find() ?: throw WakeWordException("Falta Qualcomm Listen para este dispositivo")
        val ext = File(ctx.getExternalFilesDir(null), "dspwake-train").apply { deleteRecursively(); mkdirs() }
        recordings.forEachIndexed { i, pcm ->
            val bb = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bb.asShortBuffer().put(pcm)
            File(ext, "s$i.pcm").writeBytes(bb.array())
        }
        val apk = ctx.applicationInfo.sourceDir
        val (q, codec) = QualcommFiles.unpack(ctx)
        val work = "${Assistant.home(ctx.packageName)}/train/$chipId"
        val kw = name.replace(Regex("[^\\p{L}\\p{N} ]"), "").ifBlank { "word" }
        val tool = QualcommTool::class.java.name
        val (classpath, converter) = if (codec != null) "$codec:$apk" to "chip $q/lib" else apk to "extract"
        val out = ShizukuLink.shell(
            "rm -rf $work && mkdir -p $work && cp ${ext.absolutePath}/*.pcm $work/ && " +
                "BOOTCLASSPATH=\$BOOTCLASSPATH:$apk timeout 120 ${runtime.process} / $tool udk $q/default.lm '$kw' $work/model.udk $work/*.pcm 2>&1 " +
                "| grep -E '^(RESULT|SCORE)'; [ -f $work/model.udk ] && CLASSPATH=$classpath timeout 60 app_process / " +
                "$tool $converter $work/model.udk $work/model.chip 2>&1 | grep '^RESULT'"
        ) ?: throw WakeWordException("Shizuku no está conectado")
        ext.deleteRecursively()
        out.lines().firstOrNull { it.startsWith("RESULT error") }?.let { throw WakeWordException(it.removePrefix("RESULT error ")) }
        val quality = Regex("SCORE (\\d+)").find(out)?.groupValues?.get(1)?.toInt() ?: 0
        val model = ShizukuLink.shell("base64 -w0 $work/model.chip && rm -rf $work")?.trim()
            ?.let { runCatching { android.util.Base64.decode(it, 0) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() } ?: throw WakeWordException("No se pudo crear el modelo del chip")
        return model to quality
    }

    override fun removeWord(id: String) {
        val w = load().firstOrNull { "w${it.optInt("chipId")}" == id } ?: return
        val chipId = w.optInt("chipId")
        QualcommEngine.instance?.takeIf { it.ready }?.unregister(chipId)
        modelFile(chipId).delete()
        save(load().filter { it.optInt("chipId") != chipId })
    }

    override fun setEnabled(id: String, enabled: Boolean) {
        val list = load()
        val w = list.firstOrNull { "w${it.optInt("chipId")}" == id } ?: return
        w.put("enabled", enabled)
        save(list)
        QualcommEngine.instance?.takeIf { it.ready }?.let { e ->
            if (enabled) startOnDsp(e, w) else e.stopWord(w.optInt("chipId"))
        }
    }

    /** True if the word is active on the DSP right now. */
    fun isListening(id: String) = QualcommEngine.instance?.isListening(id.removePrefix("w").toIntOrNull() ?: -1) == true

    override var sensitivity: Int
        get() = prefs.getInt("sensitivity", 40)
        set(v) {
            prefs.edit().putInt("sensitivity", v.coerceIn(0, 100)).apply()
            QualcommEngine.instance?.takeIf { it.ready }?.let { e ->
                load().filter { it.optBoolean("enabled", true) }.forEach { w ->
                    e.stopWord(w.optInt("chipId")); startOnDsp(e, w)
                }
            }
        }

    /** Sensitivity 0..100 -> Qualcomm keyword confidence bar 90..40 (40 -> 70, the tested default). */
    private fun threshold() = 90 - sensitivity / 2
}
