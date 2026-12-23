package com.aethercam.cameracore

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import com.aethercam.engine.RawBurstMeta
import com.aethercam.engine.Shading
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Larger sensors would need more memory to develop than a phone can spare. */
private const val MAX_RAW_PHOTOSITES = 16_800_000L

/**
 * Takes RAW frames one after another with exposure and white balance locked.
 * CameraX has no burst call, so there are short gaps between frames; the merge
 * aligns them and rejects whatever moved.
 */
@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
@Suppress("DEPRECATION")
internal class RawBurst(private val context: Context) : AutoCloseable {
    private val io = Executors.newSingleThreadExecutor()

    @Volatile private var latest: TotalCaptureResult? = null

    fun supported(cameras: ProcessCameraProvider): Boolean = try {
        val info = cameras.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        val formats = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        val characteristics = Camera2CameraInfo.from(info)
        val size = characteristics.getCameraCharacteristic(
            CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE,
        )
        val cfa = characteristics.getCameraCharacteristic(
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT,
        )
        ImageCapture.OUTPUT_FORMAT_RAW in formats &&
            size != null && size.width.toLong() * size.height <= MAX_RAW_PHOTOSITES &&
            cfa != null && cfa in 0..3
    } catch (e: Exception) {
        false
    }

    /** Keeps the newest preview result: it carries the colour metadata of the locked exposure. */
    fun observeResults(preview: Preview.Builder) {
        latest = null
        val interop = Camera2Interop.Extender(preview)
        interop.setCaptureRequestOption(
            CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
            CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON,
        )
        interop.setSessionCaptureCallback(
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult,
                ) {
                    latest = result
                }
            },
        )
    }

    suspend fun capture(camera: Camera, capture: ImageCapture, frames: Int, folder: File) {
        val control = Camera2CameraControl.from(camera.cameraControl)
        control.setCaptureRequestOptions(
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                .build(),
        )
        try {
            // Give the lock a few preview frames to take hold.
            delay(150)
            val result = checkNotNull(latest) { "no capture metadata yet" }
            var width = 0
            var height = 0
            var rotation = 0
            repeat(frames) { index ->
                val image = take(capture)
                image.use {
                    check(it.format == ImageFormat.RAW_SENSOR) { "camera returned a non-RAW frame" }
                    check(index == 0 || (it.width == width && it.height == height)) { "size changed" }
                    width = it.width
                    height = it.height
                    rotation = it.imageInfo.rotationDegrees
                    write(it, File(folder, RawBurstMeta.frameName(index)))
                }
            }
            val meta = metadata(camera, result, width, height, frames, rotation)
            File(folder, RawBurstMeta.FILE_NAME).writeText(meta.toJson())
        } finally {
            control.clearCaptureRequestOptions()
        }
    }

    private suspend fun take(capture: ImageCapture): ImageProxy =
        suspendCancellableCoroutine { continuation ->
            capture.takePicture(
                io,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        if (continuation.isActive) continuation.resume(image) else image.close()
                    }

                    override fun onError(exception: ImageCaptureException) {
                        continuation.resumeWithException(exception)
                    }
                },
            )
        }

    /** Streams one frame to disk, dropping the row padding. */
    private fun write(image: ImageProxy, file: File) {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val row = ByteArray(image.width * 2)
        file.outputStream().buffered(1 shl 20).use { out ->
            for (y in 0 until image.height) {
                buffer.position(y * plane.rowStride)
                buffer.get(row)
                out.write(row)
            }
        }
    }

    private fun metadata(
        camera: Camera,
        result: TotalCaptureResult,
        width: Int,
        height: Int,
        frames: Int,
        rotation: Int,
    ): RawBurstMeta {
        val info = Camera2CameraInfo.from(camera.cameraInfo)
        fun <T> need(key: CameraCharacteristics.Key<T>): T =
            checkNotNull(info.getCameraCharacteristic(key)) { "missing ${key.name}" }

        val cfa = need(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
        val pattern = need(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val dynamic = result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        val black = FloatArray(4) { i ->
            dynamic?.get(i) ?: pattern.getOffsetForIndex(i % 2, i / 2).toFloat()
        }
        val gains = checkNotNull(result.get(CaptureResult.COLOR_CORRECTION_GAINS)) { "no gains" }
        val transform =
            checkNotNull(result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)) { "no transform" }
        val ccm = FloatArray(9) { transform.getElement(it % 3, it / 3).toFloat() }
        val noise = result.get(CaptureResult.SENSOR_NOISE_PROFILE)?.firstOrNull()
        val map = result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
        val shading = map?.let {
            val values = FloatArray(it.columnCount * it.rowCount * 4)
            for (y in 0 until it.rowCount) {
                for (x in 0 until it.columnCount) {
                    val cell = it.getGainFactorVector(x, y)
                    val at = (y * it.columnCount + x) * 4
                    values[at] = cell.red
                    values[at + 1] = cell.greenEven
                    values[at + 2] = cell.greenOdd
                    values[at + 3] = cell.blue
                }
            }
            Shading(it.columnCount, it.rowCount, values)
        }
        return RawBurstMeta(
            width = width,
            height = height,
            frames = frames,
            cfa = cfa,
            black = black,
            white = need(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL).toFloat(),
            wb = floatArrayOf(gains.red, gains.greenEven, gains.greenOdd, gains.blue),
            ccm = ccm,
            noiseScale = noise?.first?.toFloat() ?: 4e-4f,
            noiseOffset = noise?.second?.toFloat() ?: 4e-6f,
            rotationDegrees = rotation,
            shading = shading,
        )
    }

    override fun close() {
        io.shutdown()
    }
}
