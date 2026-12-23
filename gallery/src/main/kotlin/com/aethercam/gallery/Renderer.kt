package com.aethercam.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.aethercam.engine.EngineVersion
import com.aethercam.engine.NativeEngine
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MAX_PIXELS = 25_000_000L
private const val JPEG_QUALITY = 97

/** Finds the person in an upright photo, for background blur. Null if there is none. */
fun interface PersonMasker {
    fun mask(photo: Bitmap): Mask?

    class Mask(val data: ByteArray, val width: Int, val height: Int)
}

/**
 * Unstyled source + recipe -> JPEG in Pictures/AetherCam: develop, rotate, blur,
 * then grade. No location data is written.
 */
class Renderer(
    private val context: Context,
    private val store: ShotStore,
    private val catalog: LookCatalog,
    private val masker: PersonMasker,
) {
    fun render(recipe: Recipe): Uri {
        val source = store.source(recipe.id)
        if (!source.isFile && recipe.rawFrames > 0) {
            Develop.run(store.folder(recipe.id), source, recipe.createdAtMillis)
        }
        // Rotate first: the person detector expects an upright picture.
        val upright = writable(orient(decode(source), ExifInterface(source)))
        if (recipe.fNumber < Recipe.NO_BLUR) {
            // Without a person there is nothing to keep sharp, so nothing is blurred.
            masker.mask(upright)?.let {
                NativeEngine.applyBokeh(upright, it.data, it.width, it.height, recipe.fNumber)
            }
        }
        val lut = catalog.lut(recipe.lookId)
        NativeEngine.applyLut(upright, lut.size, lut.table, recipe.intensity)

        val temp = File.createTempFile("render", ".jpg", context.cacheDir)
        try {
            temp.outputStream().use {
                if (!upright.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) {
                    throw IOException("JPEG encoding failed")
                }
            }
            upright.recycle()
            copyExif(source, temp)
            return publish(temp, recipe)
        } finally {
            temp.delete()
        }
    }

    private fun decode(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth.toLong() * bounds.outHeight / (sample * sample) > MAX_PIXELS) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        return BitmapFactory.decodeFile(file.path, options)
            ?: throw IOException("Cannot decode ${file.name}")
    }

    private fun orient(bitmap: Bitmap, exif: ExifInterface): Bitmap {
        val degrees = exif.rotationDegrees
        val flipped = exif.isFlipped
        if (degrees == 0 && !flipped) return bitmap
        val matrix = Matrix().apply {
            if (flipped) postScale(-1f, 1f)
            postRotate(degrees.toFloat())
        }
        val result = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        bitmap.recycle()
        return result
    }

    /** A rotated copy may be immutable; the engine writes in place. */
    private fun writable(bitmap: Bitmap): Bitmap {
        if (bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: throw IOException("Out of bitmap memory")
        bitmap.recycle()
        return copy
    }

    private fun copyExif(from: File, to: File) {
        val input = ExifInterface(from)
        val output = ExifInterface(to)
        listOf(
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
        ).forEach { tag -> input.getAttribute(tag)?.let { output.setAttribute(tag, it) } }
        output.setAttribute(ExifInterface.TAG_SOFTWARE, "AetherCam ${EngineVersion.NAME}")
        output.saveAttributes()
    }

    private fun publish(jpeg: File, recipe: Recipe): Uri {
        val resolver = context.contentResolver
        recipe.outputUri?.let(Uri::parse)?.let { existing ->
            // An edit overwrites our own earlier export, unless the user removed it.
            val replaced = runCatching {
                resolver.openOutputStream(existing, "wt")?.use { out ->
                    jpeg.inputStream().use { it.copyTo(out) }
                } != null
            }.getOrDefault(false)
            if (replaced) return existing
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(Date(recipe.createdAtMillis))
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "AetherCam_${stamp}_${recipe.id.take(4)}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/AetherCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values,
        ) ?: throw IOException("MediaStore refused the new image")
        try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("Cannot write $uri")
            stream.use { out -> jpeg.inputStream().use { it.copyTo(out) } }
            resolver.update(
                uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null,
            )
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
