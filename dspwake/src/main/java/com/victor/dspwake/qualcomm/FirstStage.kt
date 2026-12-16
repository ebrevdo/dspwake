package com.victor.dspwake.qualcomm

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Qualcomm SML v3 (sml_model_parser.h). Offsets are relative to the end of the model table. */
internal object FirstStage {
    private const val GLOBAL_HEADER = 12
    private const val TABLE = GLOBAL_HEADER + 12 + 2 * 200 // Counts and two fixed-size strings
    private const val ENTRY_SIZE = 16
    private const val SVA_GMM = 1

    @JvmStatic
    fun extract(model: ByteArray): ByteArray {
        require(model.size >= TABLE + ENTRY_SIZE) { "Cabecera SML incompleta" }
        val data = ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN)
        require(data.getInt(0) == 0x00180cc8 && data.getInt(8) == 0x0300) {
            "Se necesita un modelo SML v3 o el conversor de Qualcomm Voice Assist"
        }
        require(data.getInt(4) == model.size - GLOBAL_HEADER && model.size - GLOBAL_HEADER <= 10_000_000) {
            "Tamaño SML incorrecto"
        }

        val count = data.getInt(GLOBAL_HEADER)
        require(count in 1..3) { "Número de modelos SML incorrecto" }
        val base = TABLE + count * ENTRY_SIZE
        require(base <= model.size) { "Tabla SML incompleta" }
        val payload = model.size - base
        var stage: IntRange? = null
        for (index in 0 until count) {
            val entry = TABLE + index * ENTRY_SIZE
            val offset = data.getInt(entry + 4)
            val length = data.getInt(entry + 8)
            require(offset in 0 until payload && length in 1..(payload - offset)) {
                "Modelo fuera de los límites del contenedor SML"
            }
            if (data.getInt(entry + 12) == SVA_GMM) {
                require(stage == null) { "Hay varias primeras fases SVA" }
                stage = base + offset until base + offset + length
            }
        }
        return model.sliceArray(requireNotNull(stage) { "Falta la primera fase SVA" })
    }
}
