package com.aethercam.device

import android.app.ActivityManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Process
import android.util.Log

object DeviceProber {
    /** Reads the first back camera. Any vendor failure degrades to the safest answer. */
    fun probe(context: Context): Capabilities {
        val activity = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { activity.getMemoryInfo(it) }
        val camera = backCamera(context)
        val available = camera
            ?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.toSet()
            .orEmpty()

        return Capabilities(
            hardwareLevel = level(camera?.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)),
            hasRaw = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW in available,
            hasManualSensor =
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in available,
            totalRamMb = memory.totalMem / (1024 * 1024),
            has64Bit = Process.is64Bit(),
            glEsVersion = activity.deviceConfigurationInfo.reqGlEsVersion,
        )
    }

    private fun backCamera(context: Context): CameraCharacteristics? = try {
        val manager = context.getSystemService(CameraManager::class.java)
        manager.cameraIdList
            .map { manager.getCameraCharacteristics(it) }
            .firstOrNull {
                it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
    } catch (e: Exception) {
        Log.w("DeviceProber", "Camera characteristics unavailable", e)
        null
    }

    private fun level(value: Int?): HardwareLevel = when (value) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> HardwareLevel.LEVEL_3
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> HardwareLevel.FULL
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> HardwareLevel.LIMITED
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> HardwareLevel.EXTERNAL
        else -> HardwareLevel.LEGACY
    }
}
