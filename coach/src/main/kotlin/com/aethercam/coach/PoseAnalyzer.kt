package com.aethercam.coach

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

const val POSE_MODEL_ASSET = "models/pose_landmarker_lite.task"

/** What one analysed frame showed. [preview] is upright and not mirrored. */
class Observation(
    val timestampMillis: Long,
    val body: Map<Joint, Landmark>?,
    val lighting: Lighting?,
    val preview: Bitmap,
)

/**
 * Runs on the camera's analysis thread. The use case keeps only the latest
 * frame, so anything that arrives while this is busy is dropped.
 */
class PoseAnalyzer(
    context: Context,
    private val onObservation: (Observation) -> Unit,
) : ImageAnalysis.Analyzer, AutoCloseable {
    private val appContext = context.applicationContext
    private val throttle = FrameThrottle()
    private var landmarker: PoseLandmarker? = null
    private var closed = false

    @Volatile var targetFps = 12

    /** True once the model failed to load; framing and pose checks are then off. */
    @Volatile var unavailable = false
        private set

    @Synchronized
    override fun analyze(image: ImageProxy) {
        image.use {
            throttle.fps = targetFps
            val now = SystemClock.uptimeMillis()
            if (closed || !throttle.accept(now)) return
            val detector = detector() ?: return
            try {
                val upright = upright(it)
                val result = detector.detectForVideo(BitmapImageBuilder(upright).build(), now)
                val body = result.landmarks().firstOrNull()?.let { marks ->
                    Joint.entries.associateWith { joint ->
                        val mark = marks[joint.mediaPipeIndex]
                        Landmark(Point(mark.x(), mark.y()), mark.visibility().orElse(0f))
                    }
                }
                onObservation(Observation(now, body, body?.let { b -> lighting(upright, b) }, upright))
            } catch (e: RuntimeException) {
                Log.w("PoseAnalyzer", "Frame skipped", e)
            }
        }
    }

    private fun detector(): PoseLandmarker? {
        landmarker?.let { return it }
        if (unavailable) return null
        return try {
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(POSE_MODEL_ASSET).build())
                .setRunningMode(RunningMode.VIDEO)
                .setNumPoses(1)
                .build()
            PoseLandmarker.createFromOptions(appContext, options).also { landmarker = it }
        } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError on an unsupported device.
            Log.e("PoseAnalyzer", "Pose model unavailable", e)
            unavailable = true
            null
        }
    }

    /** Applies the shared crop and rotation so coordinates match the preview. */
    private fun upright(image: ImageProxy): Bitmap {
        val full = image.toBitmap()
        val crop = image.cropRect
        val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(full, crop.left, crop.top, crop.width(), crop.height(), matrix, true)
    }

    private fun lighting(bitmap: Bitmap, body: Map<Joint, Landmark>): Lighting? {
        val nose = body.seen(Joint.NOSE) ?: return null
        val left = body.seen(Joint.LEFT_SHOULDER) ?: return null
        val right = body.seen(Joint.RIGHT_SHOULDER) ?: return null
        // A face is a little under half as wide as the shoulders.
        val half = kotlin.math.abs(left.x - right.x) * 0.22f
        if (half <= 0f) return null
        val halfHeight = half * bitmap.width / bitmap.height * 1.25f
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val luma = ByteArray(pixels.size) { i ->
            val p = pixels[i]
            (((p shr 16 and 0xFF) * 54 + (p shr 8 and 0xFF) * 183 + (p and 0xFF) * 19) shr 8).toByte()
        }
        return LightingAnalyzer.measure(
            luma, bitmap.width, bitmap.height,
            floatArrayOf(nose.x - half, nose.y - halfHeight, nose.x + half, nose.y + halfHeight),
        )
    }

    @Synchronized
    override fun close() {
        closed = true
        landmarker?.close()
        landmarker = null
    }
}
