package com.aethercam.camera

import android.app.Application
import com.aethercam.coach.PoseSegmenter
import com.aethercam.coach.TemplateLibrary
import com.aethercam.device.EventLog
import com.aethercam.gallery.LookCatalog
import com.aethercam.gallery.PersonMasker
import com.aethercam.gallery.RenderQueue
import com.aethercam.gallery.Renderer
import com.aethercam.gallery.ShotIndex
import com.aethercam.gallery.ShotStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process-wide objects. Rendering outlives any screen. */
class AetherApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store by lazy { ShotStore(File(filesDir, "shots")) }
    val index by lazy { ShotIndex(this) }
    val catalog by lazy { LookCatalog(assets) }
    val templates by lazy {
        TemplateLibrary.parse(assets.open("pose_templates.json").bufferedReader().use { it.readText() })
    }
    val queue by lazy {
        val segmenter = PoseSegmenter(this)
        // Blur is optional: if segmentation fails the photo is still saved, unblurred.
        val masker = PersonMasker { photo ->
            runCatching { segmenter.segment(photo) }
                .onFailure { EventLog.error("segmentation failed", it) }
                .getOrNull()
                ?.let { PersonMasker.Mask(it.data, it.width, it.height) }
        }
        RenderQueue(store, Renderer(this, store, catalog, masker), index, EventLog::error)
    }

    override fun onCreate() {
        super.onCreate()
        EventLog.add("app started")
        scope.launch { queue.resumePending() }
    }
}
