package com.aethercam.coach

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** Turns gravity and gyroscope samples into tilt and steadiness. */
class MotionAnalyzer(private val windowMillis: Long = 500) {
    private val rates = ArrayDeque<Pair<Long, Float>>()
    private var gravity: FloatArray? = null

    fun onGyroscope(timeMillis: Long, x: Float, y: Float, z: Float) {
        rates.addLast(timeMillis to (x * x + y * y + z * z))
        while (rates.isNotEmpty() && timeMillis - rates.first().first > windowMillis) rates.removeFirst()
    }

    /** Device axes: x right, y to the top of the phone, z out of the screen. */
    fun onGravity(x: Float, y: Float, z: Float) {
        val previous = gravity
        gravity = if (previous == null) {
            floatArrayOf(x, y, z)
        } else {
            floatArrayOf(
                previous[0] + 0.2f * (x - previous[0]),
                previous[1] + 0.2f * (y - previous[1]),
                previous[2] + 0.2f * (z - previous[2]),
            )
        }
    }

    fun shake(): Float? =
        if (rates.isEmpty()) null else sqrt(rates.sumOf { it.second.toDouble() } / rates.size).toFloat()

    /**
     * Roll is measured against the nearest of the four ways of holding a phone,
     * so landscape shots are judged correctly too. Null when lying flat.
     */
    fun attitude(): Attitude? {
        val g = gravity ?: return null
        val (x, y, z) = Triple(g[0], g[1], g[2])
        val inPlane = sqrt(x * x + y * y)
        if (inPlane < 3f) return null
        var roll = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        while (roll > 45f) roll -= 90f
        while (roll < -45f) roll += 90f
        val pitch = Math.toDegrees(atan2(z.toDouble(), inPlane.toDouble())).toFloat()
        return Attitude(roll, pitch)
    }
}

internal const val VISIBLE = 0.5f

internal fun Map<Joint, Landmark>.seen(joint: Joint): Point? =
    this[joint]?.takeIf {
        it.visibility >= VISIBLE && it.point.x in 0f..1f && it.point.y in 0f..1f
    }?.point

/** Headroom, crop and rule-of-thirds checks on a detected body. */
object FramingAnalyzer {
    private const val THIRD_TOLERANCE = 0.09f

    fun issues(body: Map<Joint, Landmark>): List<Issue> {
        val found = mutableListOf<Issue>()
        val seen = Joint.entries.mapNotNull { body.seen(it) }
        val nose = body.seen(Joint.NOSE)
        val leftShoulder = body.seen(Joint.LEFT_SHOULDER)
        val rightShoulder = body.seen(Joint.RIGHT_SHOULDER)
        if (seen.size < 3) return listOf(Issue.NO_PERSON)

        val top = seen.minOf { it.y }
        val bottom = seen.maxOf { it.y }
        if (nose != null) {
            // The crown sits roughly one nose-to-shoulder distance above the nose.
            val shoulders = listOfNotNull(leftShoulder, rightShoulder)
            val neck = if (shoulders.isEmpty()) 0.08f else shoulders.map { it.y }.average().toFloat() - nose.y
            val crown = nose.y - abs(neck) * 0.8f
            if (crown < 0.02f) found += Issue.HEAD_CUT
            if (crown > 0.33f) found += Issue.TOO_MUCH_HEADROOM
        } else if (leftShoulder != null || rightShoulder != null) {
            found += Issue.HEAD_CUT
        }

        val ankles = listOfNotNull(body.seen(Joint.LEFT_ANKLE), body.seen(Joint.RIGHT_ANKLE))
        val knees = listOfNotNull(body.seen(Joint.LEFT_KNEE), body.seen(Joint.RIGHT_KNEE))
        val hips = listOfNotNull(body.seen(Joint.LEFT_HIP), body.seen(Joint.RIGHT_HIP))
        if (ankles.isEmpty() && knees.isNotEmpty() && knees.any { it.y > 0.93f }) {
            found += Issue.JOINT_CUT
        } else if (ankles.any { it.y > 0.965f }) {
            found += Issue.FEET_CUT
        }

        if (bottom - top < 0.3f) found += Issue.TOO_FAR

        // Centre of the torso, or of whatever is visible.
        val torso = listOfNotNull(leftShoulder, rightShoulder) + hips
        val centre = (torso.ifEmpty { seen }).map { it.x }.average().toFloat()
        val width = seen.maxOf { it.x } - seen.minOf { it.x }
        // A centred subject that fills the frame is a deliberate composition.
        val targets = if (width > 0.45f) floatArrayOf(1f / 3, 0.5f, 2f / 3) else floatArrayOf(1f / 3, 2f / 3)
        if (width <= 0.6f && targets.none { abs(centre - it) <= THIRD_TOLERANCE }) found += Issue.OFF_THIRDS
        return found
    }
}

object LightingAnalyzer {
    fun issues(light: Lighting): List<Issue> = buildList {
        if (light.clippedFraction > 0.25f) add(Issue.FACE_BLOWN)
        if (light.face < 110f && light.surround > light.face * 1.6f) add(Issue.BACKLIT)
    }

    /**
     * Measures a face box inside a luma plane. [box] is left, top, right,
     * bottom in 0..1 of the same buffer.
     */
    fun measure(luma: ByteArray, width: Int, height: Int, box: FloatArray): Lighting? {
        val l = (box[0] * width).toInt().coerceIn(0, width)
        val t = (box[1] * height).toInt().coerceIn(0, height)
        val r = (box[2] * width).toInt().coerceIn(0, width)
        val b = (box[3] * height).toInt().coerceIn(0, height)
        if (r - l < 2 || b - t < 2 || luma.size < width * height) return null
        var face = 0L
        var faceCount = 0
        var clipped = 0
        var rest = 0L
        var restCount = 0
        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                val v = luma[y * width + x].toInt() and 0xFF
                if (x in l until r && y in t until b) {
                    face += v
                    faceCount++
                    if (v >= 250) clipped++
                } else {
                    rest += v
                    restCount++
                }
            }
        }
        if (faceCount == 0 || restCount == 0) return null
        return Lighting(face.toFloat() / faceCount, rest.toFloat() / restCount, clipped.toFloat() / faceCount)
    }
}
