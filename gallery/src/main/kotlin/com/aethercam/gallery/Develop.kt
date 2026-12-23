package com.aethercam.gallery

import android.graphics.Bitmap
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.aethercam.engine.NativeEngine
import com.aethercam.engine.RawBurstMeta
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns a saved RAW burst into the unstyled `source.jpg` every later edit starts
 * from. If merging all frames fails, the first frame alone is developed, so a
 * shot is not lost to one bad frame.
 */
internal object Develop {
    fun run(folder: File, target: File, createdAtMillis: Long) {
        val meta = RawBurstMeta.fromJson(File(folder, RawBurstMeta.FILE_NAME).readText())
        val frames = (0 until meta.frames).map { map(File(folder, RawBurstMeta.frameName(it))) }
        val bitmap = Bitmap.createBitmap(meta.width, meta.height, Bitmap.Config.ARGB_8888)
        try {
            try {
                merge(meta, frames, bitmap)
            } catch (e: IllegalStateException) {
                if (frames.size == 1) throw e
                merge(meta, frames.take(1), bitmap)
            }
            write(bitmap, meta, target, createdAtMillis)
        } finally {
            bitmap.recycle()
        }
        // The merged source is safely on disk; the burst is large and no longer needed.
        (0 until meta.frames).forEach { File(folder, RawBurstMeta.frameName(it)).delete() }
        File(folder, RawBurstMeta.FILE_NAME).delete()
    }

    private fun merge(meta: RawBurstMeta, frames: List<ByteBuffer>, out: Bitmap) =
        NativeEngine.mergeRaw(
            frames.toTypedArray(), meta.width * 2, meta.width, meta.height, 0, meta.pack(),
            meta.shading, out,
        )

    /** Memory-mapped, so a burst does not have to fit in the Java heap. */
    private fun map(file: File): ByteBuffer = RandomAccessFile(file, "r").use {
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())
    }

    private fun write(bitmap: Bitmap, meta: RawBurstMeta, target: File, createdAtMillis: Long) {
        val temp = File(target.parentFile, "source.tmp")
        temp.outputStream().use {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 97, it)) {
                throw IOException("JPEG encoding failed")
            }
        }
        val exif = ExifInterface(temp)
        val orientation = when (meta.rotationDegrees) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.setAttribute(
            ExifInterface.TAG_DATETIME_ORIGINAL,
            SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(createdAtMillis)),
        )
        exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        exif.saveAttributes()
        if (!temp.renameTo(target)) throw IOException("Cannot store ${target.name}")
    }
}
