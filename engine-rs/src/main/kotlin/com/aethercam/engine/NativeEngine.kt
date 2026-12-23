package com.aethercam.engine

import android.graphics.Bitmap
import java.nio.ByteBuffer

object EngineVersion {
    const val NAME = "1.0.0"
}

/** The only door to the Rust engine. */
object NativeEngine {
    init {
        System.loadLibrary("aether_jni")
    }

    /** Grades [bitmap] in place. */
    fun applyLut(bitmap: Bitmap, size: Int, table: FloatArray, intensity: Float) {
        requireWritable(bitmap)
        checkStatus(nativeApplyLut(bitmap, size, table, intensity))
    }

    /** Blurs the background of [bitmap] in place. [mask] is 255 on the person. */
    fun applyBokeh(bitmap: Bitmap, mask: ByteArray, maskWidth: Int, maskHeight: Int, fNumber: Float) {
        requireWritable(bitmap)
        checkStatus(nativeBokeh(bitmap, mask, maskWidth, maskHeight, fNumber))
    }

    /**
     * Merges direct RAW16 [frames] into [out], which must have the sensor's size.
     * [meta] is packed as documented in `rust/aether-jni/src/lib.rs`.
     */
    fun mergeRaw(
        frames: Array<ByteBuffer>,
        rowStride: Int,
        width: Int,
        height: Int,
        reference: Int,
        meta: FloatArray,
        shading: Shading?,
        out: Bitmap,
    ) {
        requireWritable(out)
        require(frames.all { it.isDirect }) { "frames must be direct buffers" }
        checkStatus(
            nativeMergeRaw(
                frames, rowStride, width, height, reference, meta,
                shading?.gains ?: FloatArray(0), shading?.cols ?: 0, shading?.rows ?: 0, out,
            ),
        )
    }

    private fun requireWritable(bitmap: Bitmap) =
        require(bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888) {
            "engine needs a mutable ARGB_8888 bitmap"
        }

    // Status codes are defined in rust/aether-jni/src/lib.rs.
    private fun checkStatus(status: Int) = check(status == 0) { "engine failed with status $status" }

    private external fun nativeApplyLut(
        bitmap: Bitmap,
        size: Int,
        table: FloatArray,
        intensity: Float,
    ): Int

    private external fun nativeBokeh(
        bitmap: Bitmap,
        mask: ByteArray,
        maskWidth: Int,
        maskHeight: Int,
        fNumber: Float,
    ): Int

    private external fun nativeMergeRaw(
        frames: Array<ByteBuffer>,
        rowStride: Int,
        width: Int,
        height: Int,
        reference: Int,
        meta: FloatArray,
        shading: FloatArray,
        shadingCols: Int,
        shadingRows: Int,
        out: Bitmap,
    ): Int
}
