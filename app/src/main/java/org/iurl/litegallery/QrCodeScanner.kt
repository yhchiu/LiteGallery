package org.iurl.litegallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.bumptech.glide.Glide
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * Offline QR code decoder built on ZXing core.
 *
 * Supports local files, content:// URIs, and remote images (via Glide's configured loader)
 * without requiring network permissions or Google Play Services.
 */
object QrCodeScanner {

    private const val MAX_DECODE_DIMENSION = 2048
    private const val DOWNSAMPLE_RETRY_THRESHOLD = 1024

    private val decodeHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
    )

    /**
     * Loads and scans [item] for QR codes off the main thread.
     * Returns distinct non-blank QR payloads in stable detection order, or an empty list.
     */
    suspend fun scanMediaItem(context: Context, item: MediaItem): List<String> {
        if (item.isVideo || item.path.isBlank()) return emptyList()
        val appContext = context.applicationContext

        val pixelData = withContext(Dispatchers.IO) {
            loadPixels(appContext, item)
        } ?: return emptyList()

        return withContext(Dispatchers.Default) {
            decodeFromPixels(pixelData.pixels, pixelData.width, pixelData.height)
        }
    }

    /** Extracts pixels from [bitmap] (copying hardware bitmaps safely) and decodes QR codes. */
    fun decodeFromBitmap(bitmap: Bitmap): List<String> {
        val pixelData = extractPixels(bitmap) ?: return emptyList()
        return decodeFromPixels(pixelData.pixels, pixelData.width, pixelData.height)
    }

    /**
     * Decodes one or more QR codes from ARGB pixel data using a multi-pass strategy:
     * 1. Multi-QR with HybridBinarizer (handles standard single and multi-QR images)
     * 2. Multi-QR with GlobalHistogramBinarizer (handles uneven lighting / low contrast)
     * 3. Single-QR fallback with HybridBinarizer (handles slightly skewed single QR codes)
     * 4. Inverted luminance passes (handles dark-mode white-on-black QR codes)
     * 5. 2x downsampled retry for large high-res photos/screenshots with noise or antialiasing
     */
    fun decodeFromPixels(pixels: IntArray, width: Int, height: Int): List<String> {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return emptyList()

        val source = RGBLuminanceSource(width, height, pixels)
        decodePasses(source).takeIf { it.isNotEmpty() }?.let { return it }

        decodePasses(source.invert()).takeIf { it.isNotEmpty() }?.let { return it }

        if (maxOf(width, height) > DOWNSAMPLE_RETRY_THRESHOLD) {
            val downsampled = downsample2x(pixels, width, height)
            val smallSource = RGBLuminanceSource(downsampled.width, downsampled.height, downsampled.pixels)
            decodePasses(smallSource).takeIf { it.isNotEmpty() }?.let { return it }
            decodePasses(smallSource.invert()).takeIf { it.isNotEmpty() }?.let { return it }
        }

        return emptyList()
    }

    /**
     * Returns a normalized http/https URL if [rawText] is a single-line web link safe to open
     * in a browser, or null otherwise.
     */
    fun extractOpenableHttpUrl(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return null
        }
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host
        if (host.isNullOrBlank()) return null
        return trimmed
    }

    internal fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, maxDimension: Int): Int {
        if (rawWidth <= 0 || rawHeight <= 0 || maxDimension <= 0) return 1
        var sampleSize = 1
        while (maxOf(rawWidth / sampleSize, rawHeight / sampleSize) > maxDimension) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun decodePasses(source: LuminanceSource): List<String> {
        val multiReader = QRCodeMultiReader()
        tryDecodeMultiple(multiReader, BinaryBitmap(HybridBinarizer(source)))
            .takeIf { it.isNotEmpty() }?.let { return it }

        tryDecodeMultiple(multiReader, BinaryBitmap(GlobalHistogramBinarizer(source)))
            .takeIf { it.isNotEmpty() }?.let { return it }

        val singleReader = QRCodeReader()
        tryDecodeSingle(singleReader, BinaryBitmap(HybridBinarizer(source)))
            ?.let { return listOf(it) }

        tryDecodeSingle(singleReader, BinaryBitmap(GlobalHistogramBinarizer(source)))
            ?.let { return listOf(it) }

        return emptyList()
    }

    private fun tryDecodeMultiple(reader: QRCodeMultiReader, bitmap: BinaryBitmap): List<String> {
        return try {
            reader.decodeMultiple(bitmap, decodeHints)
                .mapNotNull { it.text?.takeIf(String::isNotBlank) }
                .distinct()
        } catch (_: ReaderException) {
            emptyList()
        } catch (_: ArrayIndexOutOfBoundsException) {
            emptyList()
        } finally {
            reader.reset()
        }
    }

    private fun tryDecodeSingle(reader: QRCodeReader, bitmap: BinaryBitmap): String? {
        return try {
            reader.decode(bitmap, decodeHints).text?.takeIf(String::isNotBlank)
        } catch (_: ReaderException) {
            null
        } catch (_: ArrayIndexOutOfBoundsException) {
            null
        } finally {
            reader.reset()
        }
    }

    private fun loadPixels(context: Context, item: MediaItem): PixelData? {
        if (item.isRemote) {
            return loadRemotePixelsViaGlide(context, item.path)
        }

        val bitmap = if (item.path.startsWith("content://")) {
            decodeContentUriBitmap(context, Uri.parse(item.path))
        } else {
            decodeFileBitmap(item.path)
        } ?: return null

        return try {
            extractPixels(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun decodeFileBitmap(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODE_DIMENSION)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(path, options)
    }

    private fun decodeContentUriBitmap(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODE_DIMENSION)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        }
    }

    private fun loadRemotePixelsViaGlide(context: Context, url: String): PixelData? {
        val futureTarget = Glide.with(context)
            .asBitmap()
            .load(url)
            .fitCenter()
            .override(MAX_DECODE_DIMENSION, MAX_DECODE_DIMENSION)
            .submit()
        return try {
            val bitmap = futureTarget.get()
            extractPixels(bitmap)
        } finally {
            Glide.with(context).clear(futureTarget)
        }
    }

    private fun extractPixels(bitmap: Bitmap): PixelData? {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null

        val needsCopy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.HARDWARE
        val readable = if (needsCopy) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            bitmap
        }
        return try {
            val pixels = IntArray(width * height)
            readable.getPixels(pixels, 0, width, 0, 0, width, height)
            PixelData(pixels, width, height)
        } finally {
            if (needsCopy && !readable.isRecycled) {
                readable.recycle()
            }
        }
    }

    private fun downsample2x(pixels: IntArray, width: Int, height: Int): PixelData {
        val outW = (width / 2).coerceAtLeast(1)
        val outH = (height / 2).coerceAtLeast(1)
        val out = IntArray(outW * outH)
        for (y in 0 until outH) {
            val sy0 = y * 2
            val sy1 = (sy0 + 1).coerceAtMost(height - 1)
            val row0 = sy0 * width
            val row1 = sy1 * width
            val outRow = y * outW
            for (x in 0 until outW) {
                val sx0 = x * 2
                val sx1 = (sx0 + 1).coerceAtMost(width - 1)
                val p00 = pixels[row0 + sx0]
                val p01 = pixels[row0 + sx1]
                val p10 = pixels[row1 + sx0]
                val p11 = pixels[row1 + sx1]
                val r = (((p00 shr 16) and 0xFF) + ((p01 shr 16) and 0xFF) + ((p10 shr 16) and 0xFF) + ((p11 shr 16) and 0xFF)) ushr 2
                val g = (((p00 shr 8) and 0xFF) + ((p01 shr 8) and 0xFF) + ((p10 shr 8) and 0xFF) + ((p11 shr 8) and 0xFF)) ushr 2
                val b = ((p00 and 0xFF) + (p01 and 0xFF) + (p10 and 0xFF) + (p11 and 0xFF)) ushr 2
                out[outRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return PixelData(out, outW, outH)
    }

    private data class PixelData(
        val pixels: IntArray,
        val width: Int,
        val height: Int
    )
}
