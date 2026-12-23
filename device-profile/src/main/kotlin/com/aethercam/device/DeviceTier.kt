package com.aethercam.device

enum class HardwareLevel { LEGACY, EXTERNAL, LIMITED, FULL, LEVEL_3 }

data class Capabilities(
    val hardwareLevel: HardwareLevel,
    val hasRaw: Boolean,
    val hasManualSensor: Boolean,
    val totalRamMb: Long,
    val has64Bit: Boolean,
    val glEsVersion: Int,
)

enum class DeviceTier { RAW_CANDIDATE, UNIVERSAL, BASIC }

data class TierResult(val tier: DeviceTier, val reasons: List<String>) {
    val label: String
        get() = when (tier) {
            DeviceTier.RAW_CANDIDATE -> "Tier A candidate"
            DeviceTier.UNIVERSAL -> "Tier B"
            DeviceTier.BASIC -> "Tier C"
        }
}

/**
 * Pure classification, so it can be unit tested. Tier A is only a candidate
 * until a RAW burst actually works: the app drops to JPEG after a failed one.
 * RAM thresholds sit below marketed sizes because the OS reserves some memory.
 */
object TierClassifier {
    private const val MIN_RAM_UNIVERSAL_MB = 3_500L
    private const val MIN_RAM_RAW_MB = 7_000L

    fun classify(c: Capabilities): TierResult {
        val basic = buildList {
            if (!c.has64Bit) add("32-bit system")
            if (c.hardwareLevel == HardwareLevel.LEGACY) add("legacy camera level")
            if (c.totalRamMb < MIN_RAM_UNIVERSAL_MB) add("low memory")
        }
        if (basic.isNotEmpty()) return TierResult(DeviceTier.BASIC, basic)

        val missing = buildList {
            if (!c.hasRaw) add("no RAW output")
            if (!c.hasManualSensor) add("no manual sensor control")
            if (c.hardwareLevel != HardwareLevel.FULL && c.hardwareLevel != HardwareLevel.LEVEL_3) {
                add("camera level below FULL")
            }
            if (c.totalRamMb < MIN_RAM_RAW_MB) add("not enough memory for RAW bursts")
        }
        return if (missing.isEmpty()) {
            TierResult(DeviceTier.RAW_CANDIDATE, listOf("meets RAW requirements"))
        } else {
            TierResult(DeviceTier.UNIVERSAL, missing)
        }
    }
}
