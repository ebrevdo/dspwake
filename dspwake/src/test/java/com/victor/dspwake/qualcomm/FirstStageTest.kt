package com.victor.dspwake.qualcomm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FirstStageTest {
    // Synthetic SML v3 with a speaker model before the keyword.
    private fun container(): ByteBuffer {
        val data = ByteBuffer.allocate(464).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(0x00180cc8).putInt(452).putInt(0x300).putInt(2)
        data.position(424)
        data.putInt(3).putInt(0).putInt(4).putInt(4)
        data.putInt(3).putInt(4).putInt(4).putInt(1)
        data.putInt(0).put(byteArrayOf(1, 2, 3, 4))
        return data
    }

    @Test fun findsKeywordByTypeAndPayloadOffset() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), FirstStage.extract(container().array()))
        val first = container().putInt(436, 1).putInt(452, 4)
        assertArrayEquals(ByteArray(4), FirstStage.extract(first.array()))
    }

    @Test fun rejectsBadHeadersAndMissingOrDuplicateKeywords() {
        for ((field, value) in listOf(0 to 0, 4 to 464, 8 to 0x200, 12 to 0,
            12 to Int.MAX_VALUE, 436 to 1, 452 to 4)) {
            assertThrows(IllegalArgumentException::class.java) {
                FirstStage.extract(container().putInt(field, value).array())
            }
        }
    }

    @Test fun rejectsTruncationAndOverflowBeforeCopying() {
        for (size in listOf(0, 423, 439, 455, 463)) {
            val truncated = container().putInt(4, size - 12).array().copyOf(size)
            assertThrows(IllegalArgumentException::class.java) { FirstStage.extract(truncated) }
        }
        for ((field, value) in listOf(444 to -1, 444 to Int.MAX_VALUE, 448 to 0,
            448 to Int.MAX_VALUE, 448 to 5, 432 to -1)) {
            assertThrows(IllegalArgumentException::class.java) {
                FirstStage.extract(container().putInt(field, value).array())
            }
        }
    }
}
