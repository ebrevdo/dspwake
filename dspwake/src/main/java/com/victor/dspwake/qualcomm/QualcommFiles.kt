package com.victor.dspwake.qualcomm

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Qualcomm files bundled in the library's assets (assets/dspwake/qualcomm/), put there at build
 * time by scripts/qualcomm/extract-qualcomm-files.sh. They are proprietary, so the developer
 * provides them; the library just expects them.
 *
 * The shell-side tools cannot read assets or the app's private storage, so they are unpacked
 * once per app version into the app's external files dir, which the shell user can read.
 */
internal object QualcommFiles {
    private const val ASSETS = "dspwake/qualcomm"
    const val LANGUAGE_MODEL = "default.lm"
    const val CODEC_DEX = "codec.dex"
    /** Native libraries of Qualcomm Voice Assist 6.1.3, in load order (also used by QualcommTool). */
    val CODEC_LIBS = listOf("libtensorflowlite_c.so", "libVoiceSdk.so", "libeai_floating.so", "libqvasml.so",
        "libqvapdk.so", "libqvapdkxs.so", "libqvauv.so", "libqvajni.so")

    private val withCodec = listOf(LANGUAGE_MODEL, CODEC_DEX) + CODEC_LIBS.map { "lib/$it" }

    // Voice Assist ships only arm64-v8a libraries. A partial installation on ARM64 is an error.
    fun required(entries: Array<out String>, arm64: Boolean): List<String> =
        if (arm64 && (CODEC_DEX in entries || "lib" in entries)) withCodec else listOf(LANGUAGE_MODEL)

    private fun files(ctx: Context) = required(
        ctx.assets.list(ASSETS).orEmpty(), "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
    )

    /** Files missing from the library's assets (empty if the build included them). */
    fun missing(ctx: Context): List<String> =
        files(ctx).filter { f -> runCatching { ctx.assets.open("$ASSETS/$f").close() }.isFailure }

    data class TrainingFiles(val dir: File, val codec: File?)

    /** Files readable by the shell, unpacked if needed. Select the converter from the APK. */
    @Synchronized
    fun unpack(ctx: Context): TrainingFiles {
        val files = files(ctx)
        val d = File(ctx.getExternalFilesDir(null), ASSETS)
        val result = TrainingFiles(d, if (CODEC_DEX in files) File(d, CODEC_DEX) else null)
        val stamp = File(d, ".version")
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString() }.getOrDefault("0")
        if (stamp.takeIf { it.exists() }?.readText() == version) return result
        d.deleteRecursively()
        for (f in files) {
            val target = File(d, f)
            target.parentFile?.mkdirs()
            ctx.assets.open("$ASSETS/$f").use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        stamp.writeText(version)
        return result
    }
}
