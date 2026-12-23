package com.aethercam.coach

import kotlin.math.abs

/**
 * Combines the analyzers into one hint. State changes are debounced so the HUD
 * does not flicker, and an issue must persist before it replaces another.
 */
class Coach(
    private val settleMillis: Long = 400,
    private val holdAfterMillis: Long = 600,
) {
    var template: PoseTemplate? = null
        set(value) {
            field = value
            reset()
        }

    private var shown: Issue? = null
    private var candidate: Issue? = null
    private var candidateSince = 0L
    private var cleanSince: Long? = null

    /** Every issue seen since the last [reset], for the "Show Me" card. */
    private val history = LinkedHashSet<Issue>()

    fun reset() {
        shown = null
        candidate = null
        cleanSince = null
        history.clear()
    }

    fun seenIssues(): List<Issue> = history.toList()

    fun issues(frame: FrameInfo): Pair<List<Issue>, Float?> {
        val found = mutableListOf<Issue>()
        frame.shake?.let { if (it > SHAKE_LIMIT) found += Issue.SHAKY }
        frame.attitude?.let {
            // The sensor reports "up": positive x means the right edge is higher,
            // that is, the phone is rotated anticlockwise.
            if (it.roll > ROLL_LIMIT) found += Issue.TILTED_LEFT
            if (it.roll < -ROLL_LIMIT) found += Issue.TILTED_RIGHT
            if (abs(it.pitch) > PITCH_LIMIT) found += Issue.PITCHED
        }
        val body = frame.body
        var score: Float? = null
        if (body == null) {
            found += Issue.NO_PERSON
        } else {
            found += FramingAnalyzer.issues(body)
            frame.lighting?.let { found += LightingAnalyzer.issues(it) }
            template?.let { t ->
                score = PoseMatcher.score(body, t)
                if ((score ?: 0f) < MATCH) found += Issue.POSE_MISMATCH
            }
        }
        return found.sortedBy { it.ordinal } to score
    }

    fun evaluate(frame: FrameInfo): Advice {
        val (found, score) = issues(frame)
        val top = found.firstOrNull()
        val now = frame.timestampMillis
        if (top != candidate) {
            candidate = top
            candidateSince = now
        }
        if (now - candidateSince >= settleMillis) {
            shown = candidate
            candidate?.let { history += it }
        }
        cleanSince = if (found.isEmpty()) cleanSince ?: now else null

        val clean = cleanSince
        val current = shown
        return when {
            clean != null && now - clean >= holdAfterMillis ->
                Advice(CoachState.HOLD, "Bas aise hi raho", null, score)
            found.isEmpty() -> Advice(CoachState.NEARLY, "Looking good", null, score)
            current == null -> Advice(CoachState.ADJUST, "Finding your shot", null, score)
            // One small problem, or a pose that is close, counts as nearly there.
            found.size == 1 &&
                (current == Issue.OFF_THIRDS || (current == Issue.POSE_MISMATCH && (score ?: 0f) >= NEARLY)) ->
                Advice(CoachState.NEARLY, current.hint, current, score)
            else -> Advice(CoachState.ADJUST, current.hint, current, score)
        }
    }

    companion object {
        const val SHAKE_LIMIT = 0.12f
        const val ROLL_LIMIT = 2.5f
        const val PITCH_LIMIT = 20f
        const val MATCH = 0.8f
        const val NEARLY = 0.62f
    }
}

/** Countdown that only runs while the coach says [CoachState.HOLD] and can be cancelled. */
class AutoShutter(private val countdownMillis: Long = 3_000) {
    private var startedAt: Long? = null
    private var blocked = false

    var enabled = false
        set(value) {
            field = value
            startedAt = null
            blocked = false
        }

    /** Stops the countdown; it will not restart until the pose is broken and regained. */
    fun cancel() {
        startedAt = null
        blocked = true
    }

    data class Tick(val secondsLeft: Int?, val fire: Boolean)

    fun update(state: CoachState, nowMillis: Long): Tick {
        if (!enabled || state != CoachState.HOLD) {
            startedAt = null
            if (state == CoachState.ADJUST) blocked = false
            return Tick(null, false)
        }
        if (blocked) return Tick(null, false)
        val start = startedAt ?: nowMillis.also { startedAt = it }
        val left = countdownMillis - (nowMillis - start)
        if (left <= 0) {
            startedAt = null
            blocked = true
            return Tick(null, true)
        }
        return Tick(((left + 999) / 1000).toInt(), false)
    }
}

/** Drops frames so analysis runs at no more than [fps]; the thermal governor lowers it. */
class FrameThrottle(var fps: Int = 12) {
    private var next = 0L

    fun accept(nowMillis: Long): Boolean {
        if (fps <= 0 || nowMillis < next) return false
        next = nowMillis + 1000L / fps
        return true
    }
}
