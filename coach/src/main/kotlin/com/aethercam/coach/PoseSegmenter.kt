package com.aethercam.coach

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.nio.ByteOrder

class PersonMask(val data: ByteArray, val width: Int, val height: Int)

/** Person segmentation for one still photo. Blocking; call off the main thread. */
class PoseSegmenter(context: Context) {
    private val appContext = context.applicationContext

    /** Null when no person is found. */
    fun segment(photo: Bitmap): PersonMask? {
        val scale = 1024f / maxOf(photo.width, photo.height)
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                photo, (photo.width * scale).toInt(), (photo.height * scale).toInt(), true,
            )
        } else {
            photo
        }
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(POSE_MODEL_ASSET).build())
            .setRunningMode(RunningMode.IMAGE)
            .setNumPoses(3)
            .setOutputSegmentationMasks(true)
            .build()
        try {
            PoseLandmarker.createFromOptions(appContext, options).use { detector ->
                val result = detector.detect(BitmapImageBuilder(small).build())
                val masks = result.segmentationMasks().orElse(emptyList())
                if (masks.isEmpty()) return null
                val width = masks[0].width
                val height = masks[0].height
                val out = ByteArray(width * height)
                // Union of everyone, so a companion is not blurred away.
                masks.forEach { mask ->
                    val values = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    for (i in out.indices) {
                        val v = (values.get(i).coerceIn(0f, 1f) * 255f).toInt()
                        if (v > (out[i].toInt() and 0xFF)) out[i] = v.toByte()
                    }
                    mask.close()
                }
                return PersonMask(out, width, height)
            }
        } finally {
            if (small !== photo) small.recycle()
        }
    }
}
