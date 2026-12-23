package com.aethercam.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RawBurstMetaTest {
    private val meta = RawBurstMeta(
        width = 4000, height = 3000, frames = 6, cfa = 2,
        black = floatArrayOf(64f, 65f, 66f, 67f), white = 1023f,
        wb = floatArrayOf(2f, 1f, 1f, 1.5f),
        ccm = FloatArray(9) { it / 8f },
        noiseScale = 0.0004f, noiseOffset = 0.000004f, rotationDegrees = 90,
        shading = Shading(2, 2, FloatArray(16) { 1f + it / 16f }),
    )

    @Test
    fun jsonRoundTripKeepsEveryValue() {
        val back = RawBurstMeta.fromJson(meta.toJson())
        assertArrayEquals(meta.pack(), back.pack(), 1e-7f)
        assertArrayEquals(meta.shading!!.gains, back.shading!!.gains, 1e-6f)
        assertEquals(90, back.rotationDegrees)
    }

    @Test
    fun packedLayoutMatchesTheNativeSide() {
        val packed = meta.pack()
        assertEquals(21, packed.size)
        assertEquals(2f, packed[0])
        assertEquals(1023f, packed[5])
        assertEquals(0.000004f, packed[20])
    }

    @Test(expected = IllegalArgumentException::class)
    fun tooManyFramesAreRejected() {
        RawBurstMeta(
            64, 64, 9, 0, FloatArray(4), 1023f, FloatArray(4), FloatArray(9), 0f, 0f, 0, null,
        )
    }
}
