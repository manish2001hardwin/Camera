package com.aethercam.coach

import kotlin.math.abs
import kotlin.math.atan2

/**
 * Compares limb directions, not positions, so a match does not depend on where
 * the person stands, how tall they are or how close the camera is.
 */
object PoseMatcher {
    private val segments = listOf(
        Triple(Joint.LEFT_SHOULDER, Joint.LEFT_ELBOW, 1.5f),
        Triple(Joint.RIGHT_SHOULDER, Joint.RIGHT_ELBOW, 1.5f),
        Triple(Joint.LEFT_ELBOW, Joint.LEFT_WRIST, 1.2f),
        Triple(Joint.RIGHT_ELBOW, Joint.RIGHT_WRIST, 1.2f),
        Triple(Joint.LEFT_HIP, Joint.LEFT_KNEE, 1f),
        Triple(Joint.RIGHT_HIP, Joint.RIGHT_KNEE, 1f),
        Triple(Joint.LEFT_KNEE, Joint.LEFT_ANKLE, 0.8f),
        Triple(Joint.RIGHT_KNEE, Joint.RIGHT_ANKLE, 0.8f),
        Triple(Joint.LEFT_SHOULDER, Joint.RIGHT_SHOULDER, 0.8f),
    )

    /** Errors up to this count as exact; errors at the upper bound score zero. */
    private const val FULL_MARKS = 12f
    private const val NO_MARKS = 60f

    /**
     * 0..1, or null if too little of the body is visible to judge.
     * [aspect] is frame width over height, needed to measure true angles.
     */
    fun score(body: Map<Joint, Landmark>, template: PoseTemplate, aspect: Float = 0.75f): Float? {
        var total = 0f
        var weightSeen = 0f
        var used = 0
        for ((from, to, weight) in segments) {
            val a = body.seen(from) ?: continue
            val b = body.seen(to) ?: continue
            val c = template.landmarks[from] ?: continue
            val d = template.landmarks[to] ?: continue
            var difference = abs(angle(a, b, aspect) - angle(c, d, aspect))
            if (difference > 180f) difference = 360f - difference
            total += weight * (1f - (difference - FULL_MARKS) / (NO_MARKS - FULL_MARKS)).coerceIn(0f, 1f)
            weightSeen += weight
            used++
        }
        // Arms alone are enough for a half-body shot.
        return if (used < 4) null else total / weightSeen
    }

    private fun angle(from: Point, to: Point, aspect: Float): Float =
        Math.toDegrees(atan2(((to.x - from.x) * aspect).toDouble(), (to.y - from.y).toDouble())).toFloat()

    /**
     * The front camera preview is a mirror. Flipping x and swapping sides gives
     * the skeleton as it appears on screen, so it can be compared with the
     * outline drawn there.
     */
    fun mirrored(body: Map<Joint, Landmark>): Map<Joint, Landmark> =
        body.entries.associate { (joint, mark) ->
            mirrorJoint(joint) to mark.copy(point = Point(1f - mark.point.x, mark.point.y))
        }

    private fun mirrorJoint(joint: Joint): Joint {
        val name = joint.name
        return when {
            name.startsWith("LEFT_") -> Joint.valueOf("RIGHT_" + name.removePrefix("LEFT_"))
            name.startsWith("RIGHT_") -> Joint.valueOf("LEFT_" + name.removePrefix("RIGHT_"))
            else -> joint
        }
    }
}
