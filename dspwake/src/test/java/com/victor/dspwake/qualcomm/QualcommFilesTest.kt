package com.victor.dspwake.qualcomm

import org.junit.Assert.assertEquals
import org.junit.Test

class QualcommFilesTest {
    @Test fun languageModelIsAlwaysRequired() {
        val language = listOf("default.lm")
        assertEquals(language, QualcommFiles.required(emptyArray(), arm64 = true))
        assertEquals(language, QualcommFiles.required(arrayOf("default.lm"), arm64 = true))
    }

    @Test fun partialCodecStillRequiresAllOfVoiceAssist() {
        val all = listOf("default.lm", "codec.dex") + QualcommFiles.CODEC_LIBS.map { "lib/$it" }
        for (entry in listOf("codec.dex", "lib")) {
            assertEquals(all, QualcommFiles.required(arrayOf("default.lm", entry), arm64 = true))
        }
        val complete = arrayOf("default.lm", "lib", "codec.dex")
        assertEquals(all, QualcommFiles.required(complete, arm64 = true))
        assertEquals(listOf("default.lm"), QualcommFiles.required(complete, arm64 = false))
    }
}
