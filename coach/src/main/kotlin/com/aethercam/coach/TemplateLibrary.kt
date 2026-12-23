package com.aethercam.coach

import org.json.JSONObject

/** Reads `assets/pose_templates.json`. */
object TemplateLibrary {
    fun parse(text: String): List<PoseTemplate> {
        val poses = JSONObject(text).getJSONArray("poses")
        return List(poses.length()) { i ->
            val pose = poses.getJSONObject(i)
            val scenes = pose.getJSONArray("scenes")
            val marks = pose.getJSONObject("landmarks")
            PoseTemplate(
                id = pose.getString("id"),
                name = pose.getString("name"),
                cue = pose.getString("cue"),
                scenes = buildSet {
                    for (s in 0 until scenes.length()) {
                        Scene.entries.firstOrNull { it.key == scenes.getString(s) }?.let(::add)
                    }
                },
                seated = pose.optBoolean("seated"),
                landmarks = Joint.entries.associateWith { joint ->
                    val p = marks.getJSONArray(joint.key)
                    Point(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
                },
            )
        }
    }
}
