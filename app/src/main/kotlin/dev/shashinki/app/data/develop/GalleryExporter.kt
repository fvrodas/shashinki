package dev.shashinki.app.data.develop

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.shashinki.develop.DecodedNef
import dev.shashinki.develop.JpegMetadata
import dev.shashinki.develop.RawSettings
import dev.shashinki.develop.Lut
import dev.shashinki.develop.LutApplier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/** Why an export failed. */
sealed class ExportException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Not enough memory to hold the full-size photo. */
    class OutOfMemory(cause: Throwable? = null) : ExportException("not enough memory for the full-size photo", cause)

    /** The phone's storage is full. */
    class NoSpace(cause: Throwable? = null) : ExportException("no space left on the phone", cause)

    /** Storage permission refused (Android 9 and older). */
    class PermissionDenied : ExportException("storage permission refused")

    /** The original couldn't be decoded or the gallery refused the file. */
    class WriteFailed(cause: Throwable? = null) : ExportException("couldn't save the photo", cause)
}

/** A saved export: its content URI (as text, so it is plain data) and file name. */
data class Exported(val uri: String, val displayName: String)

/** Saves developed photos to the gallery. A seam so ViewModel tests run on the JVM. */
interface PhotoExporter {
    /**
     * Applies [lut] at [strength] to [original] at full size and saves it as a JPEG in
     * `Pictures/Shashinki` with the camera's metadata, printing [stamp] if given. [onProgress]
     * gets 0..1. With no [lut] ("Original") and no [stamp], [original] is saved byte for byte.
     *
     * @throws ExportException
     */
    suspend fun export(
        original: ByteArray,
        filename: String,
        lut: Lut?,
        lutName: String,
        strength: Float,
        stamp: Stamp? = null,
        onProgress: (Float) -> Unit = {},
    ): Exported

    /**
     * Develops [decoded] raw data with [raw] settings at full size (stage B), applies [lut] at
     * [strength] (none for "Original"), prints [stamp] if given and saves it like [export]. [exif]
     * is the NEF's rebuilt EXIF segment, if any.
     *
     * @throws ExportException
     */
    suspend fun exportRaw(
        decoded: DecodedNef,
        raw: RawSettings,
        exif: ByteArray?,
        filename: String,
        lut: Lut?,
        lutName: String,
        strength: Float,
        stamp: Stamp? = null,
        onProgress: (Float) -> Unit = {},
    ): Exported
}

/**
 * Exports entirely in memory (D44, D45): decode the original at full size, apply the LUT in bands
 * of rows, encode at [QUALITY], splice in the original's EXIF segment (thumbnail unlinked) and an
 * XMP note of the look, then stream the bytes into MediaStore. Pixels stay unrotated, so the copied
 * Orientation tag keeps the photo upright in the gallery.
 */
class GalleryExporter @Inject constructor(@ApplicationContext private val context: Context) : PhotoExporter {
    private val typeface by lazy { StampPainter.typeface(context) }

    override suspend fun export(
        original: ByteArray,
        filename: String,
        lut: Lut?,
        lutName: String,
        strength: Float,
        stamp: Stamp?,
        onProgress: (Float) -> Unit,
    ): Exported {
        // "Original" without a stamp: the camera's own file, untouched (no re-encode, its metadata as is).
        val jpeg = if (lut == null && stamp == null) original else develop(original, lut, lutName, strength, stamp, typeface, onProgress)
        val name = displayName(filename, lutName)
        val takenMs = JpegMetadata.readExif(original)?.let { it.dateTimeOriginal ?: it.dateTime }?.let(::exifMillis)
        val description = if (lut == null) lutName else description(lutName, strength)
        val saved = withContext(Dispatchers.IO) { save(jpeg, name, takenMs, description) }
        onProgress(1f)
        return saved
    }

    override suspend fun exportRaw(
        decoded: DecodedNef,
        raw: RawSettings,
        exif: ByteArray?,
        filename: String,
        lut: Lut?,
        lutName: String,
        strength: Float,
        stamp: Stamp?,
        onProgress: (Float) -> Unit,
    ): Exported {
        val description = (if (lut == null) lutName else description(lutName, strength)) + rawNote(raw)
        val jpeg = developRaw(decoded, raw, exif, lut, description, strength, stamp, typeface, onProgress)
        val takenMs = exif?.let(JpegMetadata::readExifSegment)?.let { it.dateTimeOriginal ?: it.dateTime }?.let(::exifMillis)
        val saved = withContext(Dispatchers.IO) { save(jpeg, displayName(filename, lutName), takenMs, description) }
        onProgress(1f)
        return saved
    }

    private fun save(jpeg: ByteArray, name: String, takenMs: Long?, description: String): Exported {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                put(MediaStore.Images.ImageColumns.DESCRIPTION, description)
                takenMs?.let { put(MediaStore.Images.ImageColumns.DATE_TAKEN, it) }
            }
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: throw ExportException.WriteFailed()
            try {
                val out = resolver.openOutputStream(uri) ?: throw ExportException.WriteFailed()
                out.use { it.write(jpeg) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw mapWriteError(e)
            }
            return Exported(uri.toString(), name)
        }
        return saveLegacy(jpeg, name, takenMs, description)
    }

    /** Android 8–9: write the file under Pictures, then register it with MediaStore. Needs WRITE_EXTERNAL_STORAGE. */
    @Suppress("DEPRECATION") // DATA and the public directory are the API on these versions
    private fun saveLegacy(jpeg: ByteArray, name: String, takenMs: Long?, description: String): Exported {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw ExportException.WriteFailed()
            var file = File(dir, name)
            var n = 2
            while (file.exists()) file = File(dir, name.substringBeforeLast('.') + "-${n++}.jpg")
            file.writeBytes(jpeg)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATA, file.absolutePath)
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME)
                put(MediaStore.Images.ImageColumns.DESCRIPTION, description)
                takenMs?.let { put(MediaStore.Images.ImageColumns.DATE_TAKEN, it) }
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw ExportException.WriteFailed()
            return Exported(uri.toString(), file.name)
        } catch (_: SecurityException) {
            throw ExportException.PermissionDenied()
        } catch (e: IOException) {
            throw mapWriteError(e)
        }
    }

    private fun mapWriteError(e: Exception): ExportException = when {
        e is ExportException -> e
        e.message?.contains("ENOSPC") == true || e.message?.contains("No space", ignoreCase = true) == true -> ExportException.NoSpace(e)
        e is SecurityException -> ExportException.PermissionDenied()
        else -> ExportException.WriteFailed(e)
    }

    companion object {
        /** JPEG quality of exports (Q2: fixed for now). */
        const val QUALITY = 95
        const val FOLDER = "Shashinki"
        private const val MIME = "image/jpeg"

        /** Rows per band: about 3 MB of pixels at the D70's 3008 px width. */
        private const val BAND_ROWS = 256

        /**
         * The developed JPEG, in memory: full-size decode, LUT (if any) applied in bands of rows,
         * [stamp] (if any) printed upright, JPEG at [QUALITY], with the original's EXIF (thumbnail
         * unlinked) and an XMP description.
         *
         * @throws ExportException.OutOfMemory or [ExportException.WriteFailed].
         */
        suspend fun develop(
            original: ByteArray,
            lut: Lut?,
            lutName: String,
            strength: Float,
            stamp: Stamp? = null,
            typeface: Typeface = Typeface.MONOSPACE,
            onProgress: (Float) -> Unit = {},
        ): ByteArray =
            withContext(Dispatchers.Default) {
                val bitmap = try {
                    BitmapFactory.decodeByteArray(original, 0, original.size, BitmapFactory.Options().apply { inMutable = true })
                } catch (e: OutOfMemoryError) {
                    throw ExportException.OutOfMemory(e)
                } ?: throw ExportException.WriteFailed()
                try {
                    onProgress(0.1f)
                    if (lut != null) applyInBands(bitmap, LutApplier(lut), strength) { onProgress(0.1f + 0.7f * it) }
                    stamp?.let { printStamp(bitmap, JpegMetadata.readExif(original)?.orientation ?: 1, it, typeface) }
                    val encoded = ByteArrayOutputStream(original.size * 3 / 2)
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, encoded)) throw ExportException.WriteFailed()
                    onProgress(0.9f)
                    val segments = listOfNotNull(
                        JpegMetadata.exifSegment(original)?.let(JpegMetadata::withoutThumbnail),
                        JpegMetadata.xmpSegment(if (lut == null) lutName else description(lutName, strength), "Shashinki"),
                    )
                    JpegMetadata.splice(encoded.toByteArray(), *segments.toTypedArray())
                } catch (e: OutOfMemoryError) {
                    throw ExportException.OutOfMemory(e)
                } finally {
                    bitmap.recycle()
                }
            }

        /**
         * The developed JPEG from raw data, in memory: full-size render, LUT (if any) in bands, [stamp]
         * (if any), JPEG at [QUALITY], with [exif] and an XMP [description]. Pixels stay unrotated
         * (Orientation is in [exif]).
         */
        suspend fun developRaw(
            decoded: DecodedNef,
            raw: RawSettings,
            exif: ByteArray?,
            lut: Lut?,
            description: String,
            strength: Float,
            stamp: Stamp? = null,
            typeface: Typeface = Typeface.MONOSPACE,
            onProgress: (Float) -> Unit = {},
        ): ByteArray = withContext(Dispatchers.Default) {
            val image = try {
                RawRendering.full(decoded, raw) { onProgress(0.5f * it) }
            } catch (e: OutOfMemoryError) {
                throw ExportException.OutOfMemory(e)
            }
            val bitmap = try {
                createBitmap(image.width, image.height).also {
                    it.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height)
                }
            } catch (e: OutOfMemoryError) {
                throw ExportException.OutOfMemory(e)
            }
            try {
                if (lut != null) applyInBands(bitmap, LutApplier(lut), strength) { onProgress(0.5f + 0.35f * it) }
                stamp?.let { printStamp(bitmap, exif?.let(JpegMetadata::readExifSegment)?.orientation ?: 1, it, typeface) }
                val encoded = ByteArrayOutputStream(image.width * image.height / 2)
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, encoded)) throw ExportException.WriteFailed()
                onProgress(0.9f)
                val segments = listOfNotNull(exif, JpegMetadata.xmpSegment(description, "Shashinki"))
                JpegMetadata.splice(encoded.toByteArray(), *segments.toTypedArray())
            } catch (e: OutOfMemoryError) {
                throw ExportException.OutOfMemory(e)
            } finally {
                bitmap.recycle()
            }
        }

        /** Prints [stamp] on the stored (unrotated) [bitmap] so it reads upright once [orientation] is applied. */
        private fun printStamp(bitmap: Bitmap, orientation: Int, stamp: Stamp, typeface: Typeface) {
            StampPainter.drawStored(Canvas(bitmap), bitmap.width, bitmap.height, orientation, stamp, typeface)
        }

        /** " · raw +0.3 EV, warmth +0.20, highlights 0.50" (only the settings that differ from default). */
        fun rawNote(raw: RawSettings): String {
            val parts = buildList {
                add("raw")
                if (raw.exposure != 0f) add(String.format(java.util.Locale.ROOT, "%+.1f EV", raw.exposure))
                if (raw.warmth != 0f) add(String.format(java.util.Locale.ROOT, "warmth %+.2f", raw.warmth))
                if (raw.highlights != 0f) add(String.format(java.util.Locale.ROOT, "highlights %.2f", raw.highlights))
            }
            return " · " + parts.joinToString(" ")
        }

        /** Applies the LUT to [bitmap] in place, [BAND_ROWS] rows at a time through one reused buffer. */
        private suspend fun applyInBands(bitmap: Bitmap, applier: LutApplier, strength: Float, onProgress: (Float) -> Unit) {
            val w = bitmap.width
            val h = bitmap.height
            val band = IntArray(w * minOf(BAND_ROWS, h))
            var y = 0
            while (y < h) {
                coroutineContext.ensureActive()
                val rows = minOf(BAND_ROWS, h - y)
                bitmap.getPixels(band, 0, w, 0, y, w, rows)
                LutRendering.applyInPlace(band, applier, strength, 0, w * rows)
                bitmap.setPixels(band, 0, w, 0, y, w, rows)
                y += rows
                onProgress(y.toFloat() / h)
            }
        }

        /** "Emerald 400 70%". */
        fun description(lutName: String, strength: Float) = "$lutName ${(strength * 100).roundToInt()}%"

        /** `DSC_0003.JPG` + "Emerald 400" → `DSC_0003_emerald-400.jpg`. */
        fun displayName(filename: String, lutName: String): String {
            val stem = filename.substringBeforeLast('.')
            val slug = lutName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "lut" }
            return "${stem}_$slug.jpg"
        }

        /** EXIF `yyyy:MM:dd HH:mm:ss` (camera local time) → epoch ms, or `null`. */
        fun exifMillis(text: String): Long? = try {
            LocalDateTime.parse(text.trim(), EXIF_DATE).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }

        private val EXIF_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    }
}
