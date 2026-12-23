package com.aethercam.cameracore

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.aethercam.device.DeviceTier
import com.aethercam.render.CubeLut
import com.aethercam.render.LutEffect
import com.aethercam.render.LutSurfaceProcessor
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

private const val TAG = "CameraSession"

/** The only class that talks to the camera. Call from the main thread. */
class CameraSession(context: Context, private val tier: DeviceTier) {
    private val appContext = context.applicationContext

    private val surfaces = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = surfaces.asStateFlow()

    private val processor: LutSurfaceProcessor? = try {
        LutSurfaceProcessor(appContext)
    } catch (e: Exception) {
        Log.w(TAG, "Preview will be ungraded", e)
        null
    }

    private val lookState = MutableStateFlow(processor != null)

    /** False when the preview cannot be graded; saved photos are still graded. */
    val previewLookAvailable: StateFlow<Boolean> = lookState.asStateFlow()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val raw = RawBurst(appContext)
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private val rawState = MutableStateFlow(false)

    /** True while the bound camera delivers RAW frames. */
    val rawBound: StateFlow<Boolean> = rawState.asStateFlow()
    private var imageCapture: ImageCapture? = null
    private var rotation = Surface.ROTATION_0

    /**
     * Binds the camera, giving up optional features one at a time until the
     * device accepts the combination. Returns false if none opens.
     */
    suspend fun start(
        owner: LifecycleOwner,
        front: Boolean,
        wantRaw: Boolean,
        analyzer: ImageAnalysis.Analyzer,
    ): Boolean {
        val cameras = try {
            ProcessCameraProvider.awaitInstance(appContext)
        } catch (e: Exception) {
            Log.e(TAG, "Camera service unavailable", e)
            return false
        }
        provider = cameras
        val rawWanted = wantRaw && !front && raw.supported(cameras)
        val graded = lookState.value
        // Order: keep RAW, then the preview look, then the coach.
        val attempts = listOf(
            Triple(rawWanted, graded, true),
            Triple(rawWanted, false, true),
            Triple(false, graded, true),
            Triple(false, false, true),
            Triple(false, false, false),
        ).distinct()
        for ((useRaw, useLook, useCoach) in attempts) {
            if (bind(cameras, owner, front, useRaw, useLook, if (useCoach) analyzer else null)) {
                rawState.value = useRaw
                if (!useLook) lookState.value = false
                return true
            }
        }
        return false
    }

    private fun bind(
        cameras: ProcessCameraProvider,
        owner: LifecycleOwner,
        front: Boolean,
        useRaw: Boolean,
        graded: Boolean,
        analyzer: ImageAnalysis.Analyzer?,
    ): Boolean = try {
        val selector =
            if (front && cameras.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }
        val resolution = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val previewBuilder = Preview.Builder().setResolutionSelector(resolution)
        if (useRaw) raw.observeResults(previewBuilder)
        val preview = previewBuilder.build()
        preview.setSurfaceProvider { surfaces.value = it }
        val capture = buildCapture(resolution, front, useRaw)

        val group = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(capture)
            .setViewPort(ViewPort.Builder(Rational(3, 4), Surface.ROTATION_0).build())
        if (analyzer != null) group.addUseCase(buildAnalysis(analyzer))
        if (graded && processor != null) {
            group.addEffect(
                LutEffect(processor) { error ->
                    Log.e(TAG, "Preview effect failed", error)
                    lookState.value = false
                },
            )
        }
        cameras.unbindAll()
        camera = cameras.bindToLifecycle(owner, selector, group.build())
        imageCapture = capture
        true
    } catch (e: Exception) {
        Log.w(TAG, "Bind rejected (raw=$useRaw graded=$graded)", e)
        false
    }

    private fun buildAnalysis(analyzer: ImageAnalysis.Analyzer): ImageAnalysis {
        val size = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                ),
            )
            .build()
        return ImageAnalysis.Builder()
            .setResolutionSelector(size)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(analysisExecutor, analyzer) }
    }

    @androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
    @Suppress("DEPRECATION")
    private fun buildCapture(
        resolution: ResolutionSelector,
        front: Boolean,
        useRaw: Boolean,
    ): ImageCapture {
        val builder = ImageCapture.Builder()
            .setResolutionSelector(resolution)
            .setTargetRotation(rotation)
            .setCaptureMode(
                if (tier == DeviceTier.BASIC || useRaw) {
                    ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                } else {
                    ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                },
            )
        if (useRaw) {
            builder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)
            builder.setFlashMode(ImageCapture.FLASH_MODE_OFF)
            return builder.build()
        }
        // Ask for gentler vendor processing where the camera lists it.
        val facing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val info = characteristics(facing)
        val interop = Camera2Interop.Extender(builder)
        if (info?.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                ?.contains(CaptureRequest.EDGE_MODE_FAST) == true
        ) {
            interop.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        }
        if (info?.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                ?.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST) == true
        ) {
            interop.setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CaptureRequest.NOISE_REDUCTION_MODE_FAST,
            )
        }
        return builder.build()
    }

    private fun characteristics(facing: Int): CameraCharacteristics? = try {
        val manager = appContext.getSystemService(CameraManager::class.java)
        manager.cameraIdList
            .map { manager.getCameraCharacteristics(it) }
            .firstOrNull { it.get(CameraCharacteristics.LENS_FACING) == facing }
    } catch (e: Exception) {
        Log.w(TAG, "Camera characteristics unavailable", e)
        null
    }

    fun setLook(lut: CubeLut, intensity: Float) {
        processor?.setLook(lut, intensity)
    }

    /** [value] is a `Surface.ROTATION_*` constant from the orientation sensor. */
    fun setDeviceRotation(value: Int) {
        rotation = value
        imageCapture?.targetRotation = value
    }

    suspend fun capture(target: File): Unit = suspendCancellableCoroutine { continuation ->
        val capture = imageCapture
        if (capture == null) {
            continuation.resumeWithException(IllegalStateException("Camera is not ready"))
            return@suspendCancellableCoroutine
        }
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(target).build(),
            ContextCompat.getMainExecutor(appContext),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                    continuation.resume(Unit)
                }

                override fun onError(exception: ImageCaptureException) {
                    continuation.resumeWithException(exception)
                }
            },
        )
    }

    /** Captures [frames] RAW frames at one exposure into [folder]. */
    suspend fun captureBurst(frames: Int, folder: File) {
        val capture = imageCapture
        val bound = camera
        check(capture != null && bound != null && rawState.value) { "RAW is not bound" }
        raw.capture(bound, capture, frames, folder)
    }

    fun close() {
        provider?.unbindAll()
        imageCapture = null
        camera = null
        analysisExecutor.shutdown()
        raw.close()
        processor?.release()
    }
}
