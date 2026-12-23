package com.aethercam.gallery

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_ATTEMPTS = 3

/**
 * Renders one shot at a time. The recipe on disk is the queue entry, so work
 * interrupted by a process kill resumes on the next launch.
 */
class RenderQueue(
    private val store: ShotStore,
    private val renderer: Renderer,
    private val index: ShotIndex,
    private val onFailure: (String, Throwable) -> Unit,
) {
    private val mutex = Mutex()
    private val changes = MutableStateFlow(0)

    /** Ticks after every state change so screens can reload. */
    val revision: StateFlow<Int> = changes.asStateFlow()

    suspend fun submit(recipe: Recipe) {
        withContext(Dispatchers.IO) {
            mutex.withLock { save(recipe.copy(state = RenderState.PENDING, attempts = 0)) }
        }
        changes.value++
        process(recipe.id)
    }

    suspend fun resumePending() {
        val all = withContext(Dispatchers.IO) { store.all().also { index.rebuild(it) } }
        all.filter { it.state == RenderState.PENDING }.forEach { process(it.id) }
    }

    private suspend fun save(recipe: Recipe) {
        store.save(recipe)
        index.put(recipe)
    }

    private suspend fun process(id: String) = withContext(Dispatchers.Default) {
        mutex.withLock {
            val recipe = store.load(id) ?: return@withLock
            if (recipe.state != RenderState.PENDING) return@withLock
            if (recipe.attempts >= MAX_ATTEMPTS) {
                save(recipe.copy(state = RenderState.FAILED))
                return@withLock
            }
            // Count before rendering, so a crash cannot loop forever.
            val started = recipe.copy(attempts = recipe.attempts + 1)
            save(started)
            try {
                val uri = renderer.render(started)
                save(started.copy(state = RenderState.DONE, outputUri = uri.toString()))
            } catch (e: Exception) {
                fail(started, e)
            } catch (e: OutOfMemoryError) {
                fail(started, e)
            }
        }
        changes.value++
    }

    private suspend fun fail(recipe: Recipe, cause: Throwable) {
        Log.e("RenderQueue", "Render failed for ${recipe.id}", cause)
        onFailure("render failed", cause)
        save(recipe.copy(state = RenderState.FAILED))
    }
}
