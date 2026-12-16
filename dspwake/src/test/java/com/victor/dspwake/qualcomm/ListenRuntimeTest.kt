package com.victor.dspwake.qualcomm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListenRuntimeTest {
    private fun find(vararg paths: String) = ListenRuntime.find { it in paths }

    private val process64 = "/system/bin/app_process64"
    private val process32 = "/system/bin/app_process32"
    private val lib64 = "/system_ext/lib64/liblistenjni.qti.so"
    private val lib32 = "/system_ext/lib/liblistenjni.qti.so"

    @Test fun prefers64BitWhenBothPairsExist() {
        assertEquals(ListenRuntime.ARM64, find(lib32, lib64, process32, process64))
    }

    @Test fun uses32BitWhenItIsTheOnlyCompletePair() {
        assertEquals(ListenRuntime.ARM32, find(lib32, process32))
        assertEquals(ListenRuntime.ARM32, find(lib32, process32, process64))
        assertEquals(ListenRuntime.ARM32, find(lib32, process32, lib64))
    }

    @Test fun rejectsMismatchedProcessesAndLibraries() {
        assertNull(find(lib32, process64))
        assertNull(find(lib64, process32))
        assertNull(find())
    }
}
