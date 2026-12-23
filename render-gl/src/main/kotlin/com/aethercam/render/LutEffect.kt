package com.aethercam.render

import androidx.camera.core.CameraEffect
import androidx.core.util.Consumer

/** Attaches the LUT processor to the preview stream only; photos are graded by the engine. */
class LutEffect(
    processor: LutSurfaceProcessor,
    onError: (Throwable) -> Unit,
) : CameraEffect(PREVIEW, processor.executor, processor, Consumer<Throwable> { onError(it) })
