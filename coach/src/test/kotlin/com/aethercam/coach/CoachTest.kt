package com.aethercam.coach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun body(points: Map<Joint, Point>) = points.mapValues { Landmark(it.value) }

private val standing = mapOf(
    Joint.NOSE to Point(0.33f, 0.17f),
    Joint.LEFT_SHOULDER to Point(0.40f, 0.27f),
    Joint.RIGHT_SHOULDER to Point(0.26f, 0.27f),
    Joint.LEFT_ELBOW to Point(0.43f, 0.39f),
    Joint.RIGHT_ELBOW to Point(0.23f, 0.39f),
    Joint.LEFT_WRIST to Point(0.44f, 0.50f),
    Joint.RIGHT_WRIST to Point(0.22f, 0.50f),
    Joint.LEFT_HIP to Point(0.38f, 0.52f),
    Joint.RIGHT_HIP to Point(0.28f, 0.52f),
    Joint.LEFT_KNEE to Point(0.38f, 0.70f),
    Joint.RIGHT_KNEE to Point(0.28f, 0.70f),
    Joint.LEFT_ANKLE to Point(0.39f, 0.88f),
    Joint.RIGHT_ANKLE to Point(0.27f, 0.88f),
)

private val template = PoseTemplate("t", "T", "cue", setOf(Scene.STREET), false, standing)

private fun frame(
    time: Long,
    points: Map<Joint, Point>? = standing,
    roll: Float = 0f,
    shake: Float = 0.01f,
) = FrameInfo(time, Attitude(roll, 0f), shake, points?.let(::body), null)

class CoachTest {
    @Test
    fun goodFrameReachesHoldAfterADelay() {
        val coach = Coach().apply { this.template = com.aethercam.coach.template }
        assertEquals(CoachState.NEARLY, coach.evaluate(frame(0)).state)
        assertEquals(CoachState.HOLD, coach.evaluate(frame(700)).state)
    }

    @Test
    fun tiltIsReportedOnceItPersists() {
        val coach = Coach()
        coach.evaluate(frame(0, roll = 6f))
        val advice = coach.evaluate(frame(500, roll = 6f))
        assertEquals(Issue.TILTED_LEFT, advice.issue)
        assertEquals(listOf(Issue.TILTED_LEFT), coach.seenIssues())
    }

    @Test
    fun shakeOutranksFraming() {
        val coach = Coach()
        val (issues, _) = coach.issues(frame(0, points = null, shake = 0.5f))
        assertEquals(listOf(Issue.SHAKY, Issue.NO_PERSON), issues)
    }

    @Test
    fun poseScoreIgnoresPositionAndScale() {
        val moved = standing.mapValues { Point(it.value.x * 0.5f + 0.4f, it.value.y * 0.5f + 0.3f) }
        assertEquals(1f, PoseMatcher.score(body(moved), template)!!, 0.01f)
    }

    @Test
    fun raisedArmsDoNotMatchRelaxedOnes() {
        val raised = standing + mapOf(
            Joint.LEFT_ELBOW to Point(0.45f, 0.15f),
            Joint.LEFT_WRIST to Point(0.47f, 0.05f),
            Joint.RIGHT_ELBOW to Point(0.21f, 0.15f),
            Joint.RIGHT_WRIST to Point(0.19f, 0.05f),
        )
        assertTrue(PoseMatcher.score(body(raised), template)!! < 0.6f)
    }

    @Test
    fun hiddenBodyGivesNoScore() {
        val hidden = standing.mapValues { Landmark(it.value, 0.1f) }
        assertNull(PoseMatcher.score(hidden, template))
    }

    @Test
    fun mirroringSwapsSidesAndTwiceRestores() {
        val once = PoseMatcher.mirrored(body(standing))
        assertEquals(1f - 0.40f, once[Joint.RIGHT_SHOULDER]!!.point.x, 1e-6f)
        val twice = PoseMatcher.mirrored(once)
        standing.forEach { (joint, p) -> assertEquals(p.x, twice[joint]!!.point.x, 1e-6f) }
    }

    @Test
    fun framingFlagsHeadFeetAndCentre() {
        assertEquals(emptyList<Issue>(), FramingAnalyzer.issues(body(standing)))
        val high = standing.mapValues { Point(it.value.x, it.value.y - 0.14f) }
        assertTrue(Issue.HEAD_CUT in FramingAnalyzer.issues(body(high)))
        val low = standing.mapValues { Point(it.value.x, it.value.y + 0.09f) }
        assertTrue(Issue.FEET_CUT in FramingAnalyzer.issues(body(low)))
        val centred = standing.mapValues { Point(it.value.x + 0.17f, it.value.y) }
        assertEquals(listOf(Issue.OFF_THIRDS), FramingAnalyzer.issues(body(centred)))
    }

    @Test
    fun backlightNeedsADarkFaceAndBrightSurround() {
        val width = 40
        val luma = ByteArray(width * width) { i ->
            val inside = i % width in 10 until 30 && i / width in 10 until 30
            (if (inside) 50 else 220).toByte()
        }
        val light = LightingAnalyzer.measure(luma, width, width, floatArrayOf(0.25f, 0.25f, 0.75f, 0.75f))!!
        assertEquals(listOf(Issue.BACKLIT), LightingAnalyzer.issues(light))
        assertTrue(LightingAnalyzer.issues(Lighting(150f, 160f, 0f)).isEmpty())
    }

    @Test
    fun motionReportsRollInPortraitAndLandscape() {
        val motion = MotionAnalyzer()
        motion.onGravity(0.855f, 9.77f, 0f)
        assertEquals(5f, motion.attitude()!!.roll, 0.2f)
        val sideways = MotionAnalyzer()
        sideways.onGravity(9.81f, 0f, 0f)
        assertEquals(0f, sideways.attitude()!!.roll, 0.1f)
        val flat = MotionAnalyzer()
        flat.onGravity(0f, 0f, 9.81f)
        assertNull(flat.attitude())
    }

    @Test
    fun countdownFiresOnceAndCanBeCancelled() {
        val shutter = AutoShutter().apply { enabled = true }
        assertEquals(3, shutter.update(CoachState.HOLD, 0).secondsLeft)
        assertEquals(1, shutter.update(CoachState.HOLD, 2_500).secondsLeft)
        assertTrue(shutter.update(CoachState.HOLD, 3_000).fire)
        assertNull(shutter.update(CoachState.HOLD, 4_000).secondsLeft)
        shutter.update(CoachState.ADJUST, 5_000)
        shutter.update(CoachState.HOLD, 6_000)
        shutter.cancel()
        assertTrue(!shutter.update(CoachState.HOLD, 20_000).fire)
    }

    @Test
    fun disabledShutterNeverCounts() {
        assertNull(AutoShutter().update(CoachState.HOLD, 0).secondsLeft)
    }

    @Test
    fun throttleLimitsFrameRate() {
        val throttle = FrameThrottle(10)
        val accepted = (0L until 1000L step 33).count { throttle.accept(it) }
        assertTrue(accepted in 7..10)
    }
}
