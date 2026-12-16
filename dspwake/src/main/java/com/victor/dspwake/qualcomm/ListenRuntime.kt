package com.victor.dspwake.qualcomm

import java.io.File

/** Match the training process to the installed Listen library, independently of the host app's ABI. */
internal enum class ListenRuntime(val process: String, lib: String) {
    ARM64("app_process64", "lib64"),
    ARM32("app_process32", "lib");

    val jni = "/system_ext/$lib/liblistenjni.qti.so"
    val engine = "/vendor/$lib/libcapiv2udk7vendor.so"

    companion object {
        fun find(exists: (String) -> Boolean = { File(it).exists() }): ListenRuntime? =
            entries.firstOrNull { exists(it.jni) && exists("/system/bin/${it.process}") }
    }
}
