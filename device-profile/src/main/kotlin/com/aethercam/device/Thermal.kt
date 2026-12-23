package com.aethercam.device

/** What the phone may do right now. Numbers follow `PowerManager.THERMAL_STATUS_*`. */
data class CapturePlan(
    /** Frames in a RAW burst; 0 means take an ordinary JPEG (Tier B). */
    val rawFrames: Int,
    val analysisFps: Int,
    val bokehAllowed: Boolean,
)

object ThermalPolicy {
    private const val LIGHT = 1
    private const val MODERATE = 2
    private const val SEVERE = 3

    fun plan(tier: DeviceTier, thermalStatus: Int, totalRamMb: Long): CapturePlan {
        val full = if (totalRamMb >= 11_000) 8 else 6
        val raw = when {
            tier != DeviceTier.RAW_CANDIDATE -> 0
            thermalStatus <= LIGHT -> full
            thermalStatus == MODERATE -> 4
            else -> 0
        }
        val fps = when {
            thermalStatus <= LIGHT -> if (tier == DeviceTier.BASIC) 10 else 15
            thermalStatus == MODERATE -> 10
            thermalStatus == SEVERE -> 5
            else -> 0
        }
        return CapturePlan(raw, fps, thermalStatus <= SEVERE)
    }
}
