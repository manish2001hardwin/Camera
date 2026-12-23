package com.aethercam.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.compose.foundation.Image
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aethercam.coach.CoachState
import com.aethercam.gallery.Recipe
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop

private val apertures = floatArrayOf(1.4f, 1.8f, 2f, 2.8f, 4f, 5.6f, Recipe.NO_BLUR)

fun apertureLabel(f: Float): String =
    if (f >= Recipe.NO_BLUR) "Blur off" else String.format(Locale.US, "f/%.1f", f)

@Composable
fun CameraScreen(onOpenGallery: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }
    LaunchedEffect(Unit) { if (!granted) request.launch(Manifest.permission.CAMERA) }

    if (granted) {
        Viewfinder(onOpenGallery)
    } else {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Photo ke liye camera ki permission chahiye. Photos phone se bahar nahi jaati.")
            Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("Camera chalu karo") }
            TextButton(onClick = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ),
                )
            }) { Text("Settings kholo") }
        }
    }
}

@Composable
private fun Viewfinder(onOpenGallery: () -> Unit, model: CameraViewModel = viewModel()) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val surfaceRequest by model.session.surfaceRequest.collectAsStateWithLifecycle()
    val previewGraded by model.session.previewLookAvailable.collectAsStateWithLifecycle()
    val rawBound by model.session.rawBound.collectAsStateWithLifecycle()
    var showDevice by remember { mutableStateOf(false) }
    val app = context.applicationContext as AetherApp
    val looks = remember { app.catalog.looks }
    val templates = remember { app.templates }

    LaunchedEffect(owner, model.front, model.wantRaw) { model.bind(owner) }
    // A failed preview effect needs one rebind without it.
    LaunchedEffect(owner) {
        model.session.previewLookAvailable.drop(1).collect { if (!it) model.bind(owner) }
    }
    LaunchedEffect(model.lookId, model.intensity) { model.applyLook() }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.startSensors()
            try {
                model.coachLoop()
            } finally {
                model.stopSensors()
            }
        }
    }

    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                model.rotate(
                    when (orientation) {
                        in 45 until 135 -> Surface.ROTATION_270
                        in 135 until 225 -> Surface.ROTATION_180
                        in 225 until 315 -> Surface.ROTATION_90
                        else -> Surface.ROTATION_0
                    },
                )
            }
        }
        listener.enable()
        onDispose { listener.disable() }
    }

    var panel by remember { mutableStateOf<String?>(null) }
    fun toggle(name: String) { panel = if (panel == name) null else name }

    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { toggle("pose") }) { Text("Pose") }
            TextButton(onClick = { toggle("rang") }) { Text("Rang") }
            TextButton(onClick = { model.front = !model.front }) { Text("Camera badlo") }
        }

        Box(Modifier.fillMaxWidth().weight(1f, fill = false).aspectRatio(3f / 4f)) {
            surfaceRequest?.let { CameraXViewfinder(surfaceRequest = it, modifier = Modifier.fillMaxSize()) }
            val advice = model.advice
            if (model.deviceRotation == Surface.ROTATION_0) {
                model.template?.let { template ->
                    val score = advice?.poseScore
                    GhostOverlay(template, matched = score != null && score >= 0.8f)
                }
            }
            advice?.let { CoachHud(it, Modifier.align(Alignment.TopCenter).padding(12.dp)) }
            model.countdown?.let { seconds ->
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("$seconds", fontSize = 72.sp, color = Color.White)
                    Button(onClick = model::cancelCountdown) { Text("Roko") }
                }
            }
        }

        model.message?.let { Text(it, color = Color.White) }
        if (rawBound && model.capturing) Text("Phone hilao mat", color = Color.White)
        if (!previewGraded) Text("Rang saved photo mein dikhega", color = Color.White)

        if (panel == "pose") {
            ChipRow {
                FilterChip(model.template == null, { model.chooseTemplate(null) }, { Text("Koi nahi") })
                templates.forEach { template ->
                    FilterChip(
                        model.template?.id == template.id,
                        { model.chooseTemplate(template) },
                        { Text(template.name) },
                    )
                }
            }
        }
        if (panel == "rang") {
            ChipRow {
                looks.forEach { look ->
                    FilterChip(look.id == model.lookId, { model.lookId = look.id }, { Text(look.name) })
                }
            }
            Slider(
                value = model.intensity,
                onValueChange = { model.intensity = it },
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            TextButton(onClick = { showDevice = true }) { Text("Phone ki jaankari") }
        }

        if (model.plan.bokehAllowed) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val blur = model.fNumber < Recipe.NO_BLUR
                FilterChip(!blur, { model.fNumber = Recipe.NO_BLUR }, { Text("Photo") })
                FilterChip(blur, { model.fNumber = 2.8f }, { Text("Portrait") })
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onOpenGallery, modifier = Modifier.width(96.dp)) { Text("Photos") }
            Button(
                onClick = model::shoot,
                enabled = !model.capturing && surfaceRequest != null,
                shape = CircleShape,
                modifier = Modifier.size(80.dp).semantics { contentDescription = "Photo kheencho" },
            ) {}
            Spacer(Modifier.width(96.dp))
        }
    }

    model.card?.let { ShowMeCard(it, model) }
    if (showDevice) DeviceDialog(model, previewGraded, rawBound) { showDevice = false }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun ShowMeCard(card: CoachingCard, model: CameraViewModel) {
    val resolver = LocalContext.current.contentResolver
    val after by produceState<ImageBitmap?>(null, card.shotId) {
        // Poll briefly: rendering a burst or a blur can take a few seconds.
        repeat(120) {
            val uri = model.renderedUri(card.shotId)
            if (uri != null) {
                value = runCatching {
                    resolver.loadThumbnail(Uri.parse(uri), Size(720, 960), null).asImageBitmap()
                }.getOrNull()
                return@produceState
            }
            delay(500)
        }
    }
    AlertDialog(
        onDismissRequest = model::dismissCard,
        confirmButton = { TextButton(onClick = model::dismissCard) { Text("Theek hai") } },
        title = { Text("Aapki photo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Pehle")
                        Image(card.before.asImageBitmap(), "Before coaching", Modifier.fillMaxWidth())
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Ab")
                        after?.let { Image(it, "Your photo", Modifier.fillMaxWidth()) } ?: Text("Ban rahi hai")
                    }
                }
                if (card.fixed.isNotEmpty()) Text("Sudhar gaya:")
                card.fixed.forEach { Text("• ${it.hint}") }
                if (card.remaining.isNotEmpty()) Text("Agli baar:")
                card.remaining.forEach { Text("• ${it.hint}") }
            }
        },
    )
}
