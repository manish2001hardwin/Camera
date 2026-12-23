package com.aethercam.render

import org.junit.Assert.assertEquals
import org.junit.Test

class CubeLutTest {
    private val corners = (0 until 8).joinToString("\n") { "${it and 1} ${it shr 1 and 1} ${it shr 2}" }

    @Test fun parsesHeaderCommentsAndData() {
        val lut = CubeLut.parse("# c\nTITLE \"x\"\nLUT_3D_SIZE 2\nDOMAIN_MIN 0 0 0\n$corners\n")
        assertEquals(2, lut.size)
        assertEquals(24, lut.table.size)
        assertEquals(1f, lut.table[3], 0f) // second entry is pure red
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedData() {
        CubeLut.parse("LUT_3D_SIZE 2\n0 0 0\n")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHugeSize() {
        CubeLut.parse("LUT_3D_SIZE 1000\n")
    }
}
