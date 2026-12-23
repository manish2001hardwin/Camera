package com.aethercam.gallery

import org.json.JSONObject

enum class RenderState { PENDING, DONE, FAILED }

/**
 * Everything needed to re-render a shot from its untouched source. New fields
 * must have defaults so recipes written by older builds still open.
 */
data class Recipe(
    val id: String,
    val createdAtMillis: Long,
    val lookId: String,
    val lutSha256: String,
    val intensity: Float,
    val engine: String,
    val state: RenderState = RenderState.PENDING,
    val attempts: Int = 0,
    val outputUri: String? = null,
    /** Simulated aperture; [NO_BLUR] leaves the background alone. */
    val fNumber: Float = NO_BLUR,
    /** More than zero when the source is developed from a RAW burst. */
    val rawFrames: Int = 0,
) {
    fun toJson(): String = JSONObject()
        .put("schema", SCHEMA)
        .put("id", id)
        .put("createdAtMillis", createdAtMillis)
        .put("lookId", lookId)
        .put("lutSha256", lutSha256)
        .put("intensity", intensity.toDouble())
        .put("engine", engine)
        .put("state", state.name)
        .put("attempts", attempts)
        .put("fNumber", fNumber.toDouble())
        .put("rawFrames", rawFrames)
        .apply { outputUri?.let { put("outputUri", it) } }
        .toString(2)

    companion object {
        const val SCHEMA = 2
        const val NO_BLUR = 8f
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

        fun fromJson(text: String): Recipe {
            val json = JSONObject(text)
            require(json.getInt("schema") <= SCHEMA) { "recipe from a newer app version" }
            val id = json.getString("id")
            require(SAFE_ID.matches(id)) { "bad recipe id" }
            return Recipe(
                id = id,
                createdAtMillis = json.getLong("createdAtMillis"),
                lookId = json.getString("lookId"),
                lutSha256 = json.optString("lutSha256"),
                intensity = json.optDouble("intensity", 1.0).toFloat().coerceIn(0f, 1f),
                engine = json.optString("engine"),
                state = RenderState.entries.firstOrNull { it.name == json.optString("state") }
                    ?: RenderState.PENDING,
                attempts = json.optInt("attempts", 0),
                outputUri = json.optString("outputUri").ifEmpty { null },
                fNumber = json.optDouble("fNumber", NO_BLUR.toDouble()).toFloat().coerceIn(1.4f, NO_BLUR),
                rawFrames = json.optInt("rawFrames", 0).coerceIn(0, 8),
            )
        }
    }
}
