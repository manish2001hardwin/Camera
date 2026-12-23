package com.aethercam.coach

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateLibraryTest {
    private val poses = TemplateLibrary.parse(
        sequenceOf("../assets/pose_templates.json", "assets/pose_templates.json")
            .map(::File).first { it.isFile }.readText(),
    )

    @Test
    fun fortyPosesCoverEveryScene() {
        assertEquals(40, poses.size)
        Scene.entries.forEach { scene -> assertTrue(poses.count { scene in it.scenes } >= 8) }
    }

    @Test
    fun everyTemplateMatchesItself() {
        poses.forEach { pose ->
            val body = pose.landmarks.mapValues { Landmark(it.value) }
            assertEquals(pose.id, 1f, PoseMatcher.score(body, pose)!!, 0.001f)
        }
    }

    @Test
    fun aStandingTemplateIsNotRejectedByItsOwnFraming() {
        poses.filterNot { it.seated }.forEach { pose ->
            val issues = FramingAnalyzer.issues(pose.landmarks.mapValues { Landmark(it.value) })
            assertTrue("${pose.id}: $issues", issues.none { it == Issue.HEAD_CUT || it == Issue.TOO_FAR })
        }
    }

    /** Following the outline must be able to reach HOLD. */
    @Test
    fun followingAnOutlineRaisesNoFramingComplaint() {
        val failing = poses.associate { it.id to FramingAnalyzer.issues(it.landmarks.mapValues { m -> Landmark(m.value) }) }
            .filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<Issue>>(), failing)
    }
}
