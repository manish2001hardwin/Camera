package com.aethercam.engine

import org.json.JSONArray
import org.json.JSONObject

/** What is needed to develop a RAW burst later. Stored beside the frames as `raw.json`. */
class RawBurstMeta(
    val width: Int,
    val height: Int,
    val frames: Int,
    /** Camera2 colour filter arrangement, 0 to 3. */
    val cfa: Int,
    val black: FloatArray,
    val white: Float,
    /** White balance gains [R, Gr, Gb, B]. */
    val wb: FloatArray,
    /** Row-major camera RGB to linear sRGB. */
    val ccm: FloatArray,
    val noiseScale: Float,
    val noiseOffset: Float,
    val rotationDegrees: Int,
    val shading: Shading?,
) {
    init {
        require(width > 0 && height > 0 && frames in 1..MAX_FRAMES) { "bad burst size" }
        require(black.size == 4 && wb.size == 4 && ccm.size == 9) { "bad colour metadata" }
        require(cfa in 0..3) { "unsupported colour filter" }
    }

    /** The layout `nativeMergeRaw` reads. */
    fun pack(): FloatArray =
        floatArrayOf(cfa.toFloat()) + black + floatArrayOf(white) + wb + ccm +
            floatArrayOf(noiseScale, noiseOffset)

    fun toJson(): String = JSONObject()
        .put("width", width)
        .put("height", height)
        .put("frames", frames)
        .put("cfa", cfa)
        .put("black", array(black))
        .put("white", white.toDouble())
        .put("wb", array(wb))
        .put("ccm", array(ccm))
        .put("noiseScale", noiseScale.toDouble())
        .put("noiseOffset", noiseOffset.toDouble())
        .put("rotationDegrees", rotationDegrees)
        .apply {
            shading?.let {
                put("shadingCols", it.cols).put("shadingRows", it.rows).put("shading", array(it.gains))
            }
        }
        .toString()

    companion object {
        const val MAX_FRAMES = 8

        /** Name of the i-th frame: tightly packed little-endian RAW16. */
        fun frameName(index: Int) = "raw_$index.bin"

        const val FILE_NAME = "raw.json"

        fun fromJson(text: String): RawBurstMeta {
            val json = JSONObject(text)
            fun floats(name: String): FloatArray {
                val a = json.getJSONArray(name)
                return FloatArray(a.length()) { a.getDouble(it).toFloat() }
            }
            val shading = if (json.has("shading")) {
                Shading(json.getInt("shadingCols"), json.getInt("shadingRows"), floats("shading"))
            } else {
                null
            }
            return RawBurstMeta(
                width = json.getInt("width"),
                height = json.getInt("height"),
                frames = json.getInt("frames"),
                cfa = json.getInt("cfa"),
                black = floats("black"),
                white = json.getDouble("white").toFloat(),
                wb = floats("wb"),
                ccm = floats("ccm"),
                noiseScale = json.getDouble("noiseScale").toFloat(),
                noiseOffset = json.getDouble("noiseOffset").toFloat(),
                rotationDegrees = json.getInt("rotationDegrees"),
                shading = shading,
            )
        }

        private fun array(values: FloatArray) = JSONArray().apply { values.forEach { put(it.toDouble()) } }
    }
}
