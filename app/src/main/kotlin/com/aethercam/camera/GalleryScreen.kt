package com.aethercam.camera

import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aethercam.engine.EngineVersion
import com.aethercam.gallery.Recipe
import com.aethercam.gallery.RenderState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GalleryScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as AetherApp
    val revision by app.queue.revision.collectAsStateWithLifecycle()
    val rows by remember { app.index.observe() }.collectAsStateWithLifecycle(emptyList())
    // The index gives the order; each recipe file holds the truth.
    val shots by produceState(emptyList<Recipe>(), rows) {
        value = withContext(Dispatchers.IO) { rows.mapNotNull { app.store.load(it.id) } }
    }
    var editing by remember { mutableStateOf<Recipe?>(null) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TextButton(onClick = onBack) { Text("Back to camera") }
        if (shots.isEmpty()) Text("No photos yet.")
        LazyVerticalGrid(
            columns = GridCells.Adaptive(120.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(shots, key = { it.id }) { shot ->
                Box(
                    Modifier.aspectRatio(1f).clickable(enabled = shot.state != RenderState.PENDING) {
                        editing = shot
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Thumbnail(shot, revision)
                    if (shot.state == RenderState.PENDING) Text("Processing")
                    if (shot.state == RenderState.FAILED) Text("Failed: tap")
                }
            }
        }
    }

    editing?.let { shot -> Editor(shot, app, onDone = { editing = null }) }
}

@Composable
private fun Thumbnail(shot: Recipe, revision: Int) {
    val resolver = LocalContext.current.contentResolver
    val image by produceState<ImageBitmap?>(null, shot, revision) {
        value = withContext(Dispatchers.IO) {
            shot.outputUri?.let { uri ->
                runCatching {
                    resolver.loadThumbnail(Uri.parse(uri), Size(512, 512), null).asImageBitmap()
                }.getOrNull()
            }
        }
    }
    image?.let {
        Image(it, contentDescription = "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** Non-destructive: saving re-renders from the untouched source. */
@Composable
private fun Editor(shot: Recipe, app: AetherApp, onDone: () -> Unit) {
    var lookId by remember(shot.id) { mutableStateOf(shot.lookId) }
    var intensity by remember(shot.id) { mutableFloatStateOf(shot.intensity) }
    var fNumber by remember(shot.id) { mutableFloatStateOf(shot.fNumber) }

    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Edit look") },
        text = {
            Column {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    app.catalog.looks.forEach { look ->
                        FilterChip(
                            selected = look.id == lookId,
                            onClick = { lookId = look.id },
                            label = { Text(look.name) },
                        )
                    }
                }
                Text("Strength")
                Slider(value = intensity, onValueChange = { intensity = it })
                Text("Aperture: ${apertureLabel(fNumber)}")
                Slider(
                    value = fNumber,
                    onValueChange = { fNumber = it },
                    valueRange = 1.4f..Recipe.NO_BLUR,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val look = app.catalog.find(lookId)
                val updated = shot.copy(
                    lookId = look.id,
                    lutSha256 = look.sha256,
                    intensity = intensity,
                    engine = EngineVersion.NAME,
                    fNumber = fNumber,
                )
                app.scope.launch { app.queue.submit(updated) }
                onDone()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}
