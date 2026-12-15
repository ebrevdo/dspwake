package com.victor.dspwake.qualcomm

import android.content.Context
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

    private val all = listOf(LANGUAGE_MODEL, CODEC_DEX) + CODEC_LIBS.map { "lib/$it" }

    /** Files missing from the library's assets (empty if the build included them). */
    fun missing(ctx: Context): List<String> =
        all.filter { f -> runCatching { ctx.assets.open("$ASSETS/$f").close() }.isFailure }

    /** Directory readable by the shell with all the files, unpacked if needed. */
    @Synchronized
    fun dir(ctx: Context): File {
        val d = File(ctx.getExternalFilesDir(null), ASSETS)
        val stamp = File(d, ".version")
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString() }.getOrDefault("0")
        if (stamp.takeIf { it.exists() }?.readText() == version) return d
        d.deleteRecursively()
        File(d, "lib").mkdirs()
        for (f in all) ctx.assets.open("$ASSETS/$f").use { i -> File(d, f).outputStream().use { i.copyTo(it) } }
        stamp.writeText(version)
        return d
    }
}
