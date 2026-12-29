package app.vaultstickies.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.core.content.FileProvider
import app.vaultstickies.note.Drawing
import app.vaultstickies.note.Images
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Loads the images of notes to show them, and makes files of new ones. */
object NoteImages {
    /** Longest side of a photo added here, in pixels, as on the desktop. */
    private const val MAX_SIDE = 2048
    /** For cards, the editor and widgets. */
    const val CARD = 640
    const val FULL = 1440
    private const val WIDGET = 560
    /** The largest an image in a widget gets, in bytes. */
    const val WIDGET_BYTES = 40_000

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).coerceAtMost(96L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cached(file: String, side: Int): Bitmap? = cache.get("$side/$file")

    /** The image at most [side] pixels long, or null when it isn't on this phone or can't be read. Files never change, so it is kept by name. */
    suspend fun load(vault: Vault, file: String, side: Int): Bitmap? = cached(file, side) ?: withContext(Dispatchers.IO) {
        runCatching { vault.readImage(file)?.let { decode(it, file, side) } }.getOrNull()?.also { cache.put("$side/$file", it) }
    }

    internal fun decode(data: ByteArray, file: String, side: Int): Bitmap? =
        if (Images.isDrawing(file)) Drawing.parse(data.toString(Charsets.UTF_8))?.let { draw(it, side) } else photo(data, side)

    private fun draw(d: Drawing, side: Int): Bitmap {
        val k = min(side / max(d.width, d.height), 3f)
        val b = Bitmap.createBitmap(max(1, (d.width * k).roundToInt()), max(1, (d.height * k).roundToInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        c.scale(k, k)
        c.translate(-d.x, -d.y)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        for (s in d.strokes) {
            p.color = s.color
            p.alpha = (s.opacity * 255).roundToInt()
            p.strokeWidth = s.width
            c.drawPath(Path().apply {
                moveTo(s.points[0], s.points[1])
                if (s.size == 1) lineTo(s.points[0], s.points[1])
                for (i in 1 until s.size) lineTo(s.points[2 * i], s.points[2 * i + 1])
            }, p)
        }
        return b
    }

    /** A photo at most [side] pixels long, turned the right way up. */
    private fun photo(data: ByteArray, side: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        val long = max(o.outWidth, o.outHeight)
        if (long <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (long / (inSampleSize * 2) >= side) inSampleSize *= 2
        }
        val b = BitmapFactory.decodeByteArray(data, 0, data.size, opts) ?: return null
        val m = Matrix()
        val k = side.toFloat() / max(b.width, b.height)
        if (k < 1) m.postScale(k, k)
        when (runCatching { ExifInterface(data.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
            2 -> m.postScale(-1f, 1f)
            3 -> m.postRotate(180f)
            4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.postRotate(90f)
            7 -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            8 -> m.postRotate(270f)
        }
        return if (m.isIdentity) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    private fun Bitmap.bytes(format: Bitmap.CompressFormat, quality: Int) =
        ByteArrayOutputStream().also { compress(format, quality, it) }.toByteArray()

    private fun onWhite(b: Bitmap): Bitmap = if (!b.hasAlpha()) b else
        Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { Canvas(it).run { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) } }

    /**
     * A photo's file and its extension, at a sensible size. The new file has
     * none of the original's hidden data, such as where it was taken.
     */
    internal fun shrink(data: ByteArray): Pair<ByteArray, String>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        if (o.outMimeType == "image/gif") return data to "gif" // it may move
        val b = photo(data, MAX_SIDE) ?: return null
        // Screenshots stay sharp and keep see-through parts, unless that makes a huge file.
        if (o.outMimeType == "image/png") b.bytes(Bitmap.CompressFormat.PNG, 100).let { if (it.size < 2_000_000) return it to "png" }
        return onWhite(b).bytes(Bitmap.CompressFormat.JPEG, 85) to "jpg"
    }

    /** Copies a photo into the notes folder; returns its file name. */
    suspend fun add(context: Context, vault: Vault, uri: Uri): String = withContext(Dispatchers.IO) {
        val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Couldn't open that image.")
        val (bytes, ext) = shrink(data) ?: error("This phone can't open that kind of image.")
        vault.addImage("Photo", ext, bytes)
    }

    /** A small JPEG for a widget. */
    suspend fun forWidget(vault: Vault, file: String): ByteArray? {
        val b = load(vault, file, WIDGET) ?: return null
        return withContext(Dispatchers.Default) {
            var img = onWhite(b)
            repeat(4) {
                for (q in listOf(80, 60, 40)) img.bytes(Bitmap.CompressFormat.JPEG, q).let { if (it.size <= WIDGET_BYTES) return@withContext it }
                img = Bitmap.createScaledBitmap(img, max(1, img.width * 2 / 3), max(1, img.height * 2 / 3), true)
            }
            null
        }
    }

    private fun shared(context: Context, dir: String) = File(context.cacheDir, dir).apply { mkdirs() }

    private fun uriOf(context: Context, f: File) = FileProvider.getUriForFile(context, "${context.packageName}.files", f)

    /** Where the camera app puts a new photo. */
    fun cameraTarget(context: Context): Uri {
        val dir = shared(context, "images")
        dir.listFiles().orEmpty().filter { it.lastModified() < System.currentTimeMillis() - 3_600_000 }.forEach { it.delete() }
        return uriOf(context, File(dir, "camera-${System.currentTimeMillis()}.jpg"))
    }

    /** An intent that shows the image in another app. */
    suspend fun viewIntent(context: Context, vault: Vault, file: String): Intent? = withContext(Dispatchers.IO) {
        val data = vault.readImage(file) ?: return@withContext null
        val f = File(shared(context, "images"), file).apply { writeBytes(data) }
        val uri = uriOf(context, f)
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri) ?: "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
