package com.aethercam.camera

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.aethercam.cameracore.CameraSession
import com.aethercam.coach.Advice
import com.aethercam.coach.AutoShutter
import com.aethercam.coach.Coach
import com.aethercam.coach.FrameInfo
import com.aethercam.coach.Issue
import com.aethercam.coach.MotionAnalyzer
import com.aethercam.coach.Observation
import com.aethercam.coach.PoseAnalyzer
import com.aethercam.coach.PoseMatcher
import com.aethercam.coach.PoseTemplate
import com.aethercam.coach.Scene
import com.aethercam.coach.SensorFeed
import com.aethercam.device.DeviceProber
import com.aethercam.device.EventLog
import com.aethercam.device.ThermalMonitor
import com.aethercam.device.ThermalPolicy
import com.aethercam.device.TierClassifier
import com.aethercam.engine.EngineVersion
import com.aethercam.gallery.Recipe
import com.aethercam.gallery.RenderState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The "Show Me" card: what the coach asked for and what changed by the shutter. */
data class CoachingCard(
    val shotId: String,
    val before: Bitmap,
    val fixed: List<Issue>,
    val remaining: List<Issue>,
)

class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as AetherApp
    private val preferences = application.getSharedPreferences("settings", 0)

    val capabilities = DeviceProber.probe(application)
    val tier = TierClassifier.classify(capabilities)
    val session = CameraSession(application, tier.tier)
    val thermal = ThermalMonitor(application)

    var lookId by mutableStateOf("natural_daylight")
    var intensity by mutableFloatStateOf(1f)
    var fNumber by mutableFloatStateOf(Recipe.NO_BLUR)
    var front by mutableStateOf(false)
    var scene by mutableStateOf<Scene?>(null)
        private set
    var template by mutableStateOf<PoseTemplate?>(null)
        private set
    var coachOn by mutableStateOf(true)
    var hdrOn by mutableStateOf(true)

    /** Set after a failed burst: this device has not earned Tier A. */
    var rawFailed by mutableStateOf(preferences.getBoolean(RAW_FAILED, false))
        private set
    var deviceRotation by mutableIntStateOf(Surface.ROTATION_0)
        private set
    var advice by mutableStateOf<Advice?>(null)
        private set
    var countdown by mutableStateOf<Int?>(null)
        private set
    var autoShutter by mutableStateOf(false)
        private set
    var capturing by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var card by mutableStateOf<CoachingCard?>(null)
        private set
    var thermalStatus by mutableIntStateOf(thermal.status.value)
        private set

    private val motion = MotionAnalyzer()
    private val sensors = SensorFeed(application, motion)
    private val coach = Coach()
    private val shutter = AutoShutter()

    @Volatile private var observation: Observation? = null
    private var before: Bitmap? = null

    val analyzer = PoseAnalyzer(application) { observation = it }
    val coachUnavailable get() = analyzer.unavailable

    init {
        viewModelScope.launch {
            thermal.status.collect {
                thermalStatus = it
                analyzer.targetFps = ThermalPolicy.plan(tier.tier, it, capabilities.totalRamMb).analysisFps
            }
        }
    }

    val plan get() = ThermalPolicy.plan(tier.tier, thermalStatus, capabilities.totalRamMb)

    /** Whether the camera should be bound for RAW right now. */
    val wantRaw get() = hdrOn && !rawFailed && plan.rawFrames > 0

    fun startSensors() = sensors.start()

    fun stopSensors() {
        sensors.stop()
        cancelCountdown()
    }

    suspend fun bind(owner: LifecycleOwner) {
        observation = null
        message = if (session.start(owner, front, wantRaw, analyzer)) null else "Camera nahi khul paya"
    }

    suspend fun applyLook() {
        val id = lookId
        val strength = intensity
        val lut = withContext(Dispatchers.IO) { app.catalog.lut(id) }
        session.setLook(lut, strength)
    }

    fun rotate(value: Int) {
        deviceRotation = value
        session.setDeviceRotation(value)
    }

    fun chooseScene(value: Scene?) {
        scene = value
        chooseTemplate(null)
    }

    fun chooseTemplate(value: PoseTemplate?) {
        template = value
        coach.template = value
        // A chosen pose turns on the self-shutter; without one it stays off.
        if (autoShutter != (value != null)) toggleAutoShutter()
        before = null
    }

    fun toggleAutoShutter() {
        autoShutter = !autoShutter
        shutter.enabled = autoShutter
        countdown = null
    }

    fun cancelCountdown() {
        shutter.cancel()
        countdown = null
    }

    /** Runs the coach about ten times a second while the viewfinder is visible. */
    suspend fun coachLoop() {
        while (true) {
            tick(android.os.SystemClock.uptimeMillis())
            delay(100)
        }
    }

    private fun tick(now: Long) {
        if (!coachOn || capturing || card != null) {
            advice = null
            countdown = null
            return
        }
        val seen = observation?.takeIf { now - it.timestampMillis < STALE_MILLIS }
        // The preview is portrait, so framing checks apply only to a portrait hold.
        val portrait = deviceRotation == Surface.ROTATION_0
        val body = seen?.body?.let { if (front) PoseMatcher.mirrored(it) else it }
        val frame = FrameInfo(now, motion.attitude(), motion.shake(), body, seen?.lighting)
        val next = if (portrait && seen != null) {
            coach.evaluate(frame)
        } else {
            // Without a picture to judge, only tilt and steadiness are reported.
            coach.issues(frame.copy(body = null)).first
                .firstOrNull { it != Issue.NO_PERSON }
                ?.let { Advice(com.aethercam.coach.CoachState.ADJUST, it.hint, it, null) }
        }
        advice = next
        if (next != null && next.issue != null && before == null) before = seen?.preview
        if (next != null) {
            val step = shutter.update(next.state, now)
            countdown = step.secondsLeft
            if (step.fire) shoot()
        } else {
            countdown = null
        }
    }

    fun shoot() {
        if (capturing) return
        capturing = true
        countdown = null
        val id = UUID.randomUUID().toString().replace("-", "")
        val look = app.catalog.find(lookId)
        val strength = intensity
        val aperture = if (plan.bokehAllowed) fNumber else Recipe.NO_BLUR
        val frames = plan.rawFrames
        val beforeShot = before
        val now = android.os.SystemClock.uptimeMillis()
        val remaining = observation?.takeIf { now - it.timestampMillis < STALE_MILLIS }?.let {
            val body = it.body?.let { b -> if (front) PoseMatcher.mirrored(b) else b }
            coach.issues(FrameInfo(now, motion.attitude(), motion.shake(), body, it.lighting)).first
        }.orEmpty()
        val seenIssues = coach.seenIssues()
        viewModelScope.launch {
            try {
                val rawFrames = takeSource(id, frames)
                val recipe = Recipe(
                    id = id,
                    createdAtMillis = System.currentTimeMillis(),
                    lookId = look.id,
                    lutSha256 = look.sha256,
                    intensity = strength,
                    engine = EngineVersion.NAME,
                    fNumber = aperture,
                    rawFrames = rawFrames,
                )
                // The app scope keeps rendering if this screen goes away.
                app.scope.launch { app.queue.submit(recipe) }
                message = null
                if (beforeShot != null && seenIssues.isNotEmpty()) {
                    card = CoachingCard(id, beforeShot, seenIssues - remaining.toSet(), remaining)
                }
                before = null
                coach.reset()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Capture failed", e)
                EventLog.error("capture failed", e)
                withContext(Dispatchers.IO) { app.store.discard(id) }
                message = "Photo nahi khinchi, dobara try karo"
            } finally {
                capturing = false
            }
        }
    }

    /** Writes the unstyled source and returns the number of RAW frames, 0 for a JPEG. */
    private suspend fun takeSource(id: String, frames: Int): Int {
        val target = withContext(Dispatchers.IO) { app.store.prepare(id) }
        // While RAW is bound there is no JPEG output, even if heat has just
        // lowered the plan to zero frames and the rebind has not happened yet.
        if (session.rawBound.value) {
            val count = frames.coerceAtLeast(1)
            try {
                session.captureBurst(count, app.store.folder(id))
                return count
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "RAW burst failed; using JPEG from now on", e)
                EventLog.error("raw burst failed", e)
                rawFailed = true
                preferences.edit { putBoolean(RAW_FAILED, true) }
                error("RAW is not usable on this phone")
            }
        }
        session.capture(target)
        return 0
    }

    /** The finished photo for the card, or null while it is still rendering. */
    suspend fun renderedUri(shotId: String): String? = withContext(Dispatchers.IO) {
        app.store.load(shotId)?.takeIf { it.state == RenderState.DONE }?.outputUri
    }

    fun dismissCard() {
        card = null
    }

    override fun onCleared() {
        sensors.stop()
        session.close()
        analyzer.close()
        thermal.close()
    }

    private companion object {
        const val TAG = "CameraViewModel"
        const val RAW_FAILED = "rawFailed"
        const val STALE_MILLIS = 700L
    }
}
