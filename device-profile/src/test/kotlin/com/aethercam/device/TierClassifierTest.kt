package com.aethercam.device

import org.junit.Assert.assertEquals
import org.junit.Test

class TierClassifierTest {
    private val flagship = Capabilities(HardwareLevel.LEVEL_3, true, true, 11_500, true, 0x30002)

    private fun tier(c: Capabilities) = TierClassifier.classify(c).tier

    @Test fun flagshipIsRawCandidate() = assertEquals(DeviceTier.RAW_CANDIDATE, tier(flagship))

    @Test fun missingRawIsUniversal() =
        assertEquals(DeviceTier.UNIVERSAL, tier(flagship.copy(hasRaw = false)))

    @Test fun modestMemoryIsUniversal() =
        assertEquals(DeviceTier.UNIVERSAL, tier(flagship.copy(totalRamMb = 5_600)))

    @Test fun thirtyTwoBitIsBasic() =
        assertEquals(DeviceTier.BASIC, tier(flagship.copy(has64Bit = false)))

    @Test fun legacyCameraIsBasic() =
        assertEquals(DeviceTier.BASIC, tier(flagship.copy(hardwareLevel = HardwareLevel.LEGACY)))
}
