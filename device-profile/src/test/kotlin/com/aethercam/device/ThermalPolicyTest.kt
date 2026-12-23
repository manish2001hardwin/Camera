package com.aethercam.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalPolicyTest {
    @Test
    fun tierAStepsDownToTierBAsItHeats() {
        val frames = (0..6).map { ThermalPolicy.plan(DeviceTier.RAW_CANDIDATE, it, 8_000).rawFrames }
        assertEquals(listOf(6, 6, 4, 0, 0, 0, 0), frames)
        assertEquals(8, ThermalPolicy.plan(DeviceTier.RAW_CANDIDATE, 0, 12_000).rawFrames)
    }

    @Test
    fun otherTiersNeverUseRaw() {
        assertEquals(0, ThermalPolicy.plan(DeviceTier.UNIVERSAL, 0, 12_000).rawFrames)
    }

    @Test
    fun analysisStaysWithinTenToFifteenUntilSevere() {
        (0..2).forEach {
            assertTrue(ThermalPolicy.plan(DeviceTier.UNIVERSAL, it, 6_000).analysisFps in 10..15)
        }
        assertEquals(0, ThermalPolicy.plan(DeviceTier.UNIVERSAL, 4, 6_000).analysisFps)
    }

    @Test
    fun eventLogIsBoundedAndSingleLine() {
        EventLog.clear()
        repeat(250) { EventLog.add("event\n$it", it.toLong()) }
        assertEquals(200, EventLog.snapshot().size)
        assertEquals("event 249", EventLog.snapshot().last().second)
        assertTrue("[device]" in DiagnosticsReport.build(mapOf("device" to mapOf("a" to "b")), emptyList()))
    }
}
