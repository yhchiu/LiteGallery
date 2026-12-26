package org.iurl.litegallery

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeScannerTest {

    @Test
    fun decodeFromPixels_decodesSingleUrlQrCode() {
        val expected = "https://gallery.example/share/abc?v=1"
        val (pixels, width, height) = renderQrPixels(expected, size = 256)

        val results = QrCodeScanner.decodeFromPixels(pixels, width, height)

        assertEquals(listOf(expected), results)
    }

    @Test
    fun decodeFromPixels_decodesUtf8ChineseText() {
        val expected = "LiteGallery 圖片 QR Code 辨識測試"
        val (pixels, width, height) = renderQrPixels(expected, size = 300)

        val results = QrCodeScanner.decodeFromPixels(pixels, width, height)

        assertEquals(listOf(expected), results)
    }

    @Test
    fun decodeFromPixels_decodesInvertedWhiteOnBlackQrCode() {
        val expected = "dark-mode-qr-payload"
        val (pixels, width, height) = renderQrPixels(expected, size = 256, inverted = true)

        val results = QrCodeScanner.decodeFromPixels(pixels, width, height)

        assertEquals(listOf(expected), results)
    }

    @Test
    fun decodeFromPixels_decodesMultipleDistinctQrCodesInOneImage() {
        val first = "https://one.example/first"
        val second = "WIFI:T:WPA;S:GuestNet;P:example-pass;;"
        val qrA = renderQrPixels(first, size = 240)
        val qrB = renderQrPixels(second, size = 240)

        val gap = 64
        val canvasW = qrA.width + gap + qrB.width + 64
        val canvasH = maxOf(qrA.height, qrB.height) + 64
        val canvas = IntArray(canvasW * canvasH) { WHITE }
        blit(qrA, canvas, canvasW, offsetX = 32, offsetY = 32)
        blit(qrB, canvas, canvasW, offsetX = 32 + qrA.width + gap, offsetY = 32)

        val results = QrCodeScanner.decodeFromPixels(canvas, canvasW, canvasH)

        assertEquals(2, results.size)
        assertTrue(results.contains(first))
        assertTrue(results.contains(second))
    }

    @Test
    fun decodeFromPixels_deduplicatesIdenticalQrCodes() {
        val payload = "duplicate-payload"
        val qrA = renderQrPixels(payload, size = 220)
        val qrB = renderQrPixels(payload, size = 220)

        val canvasW = qrA.width * 2 + 128
        val canvasH = qrA.height + 64
        val canvas = IntArray(canvasW * canvasH) { WHITE }
        blit(qrA, canvas, canvasW, offsetX = 32, offsetY = 32)
        blit(qrB, canvas, canvasW, offsetX = 64 + qrA.width, offsetY = 32)

        val results = QrCodeScanner.decodeFromPixels(canvas, canvasW, canvasH)

        assertEquals(listOf(payload), results)
    }

    @Test
    fun decodeFromPixels_returnsEmptyForBlankOrInvalidInput() {
        val blank = IntArray(128 * 128) { WHITE }
        assertTrue(QrCodeScanner.decodeFromPixels(blank, 128, 128).isEmpty())
        assertTrue(QrCodeScanner.decodeFromPixels(IntArray(0), 0, 0).isEmpty())
        assertTrue(QrCodeScanner.decodeFromPixels(IntArray(10), 10, 10).isEmpty())
    }

    @Test
    fun extractOpenableHttpUrl_acceptsOnlySafeHttpAndHttpsLinks() {
        assertEquals(
            "https://docs.example/guide?id=42#top",
            QrCodeScanner.extractOpenableHttpUrl("  https://docs.example/guide?id=42#top  ")
        )
        assertEquals(
            "http://example.com",
            QrCodeScanner.extractOpenableHttpUrl("http://example.com")
        )

        assertNull(QrCodeScanner.extractOpenableHttpUrl("hello world"))
        assertNull(QrCodeScanner.extractOpenableHttpUrl("https://example.com with spaces"))
        assertNull(QrCodeScanner.extractOpenableHttpUrl("javascript:alert(1)"))
        assertNull(QrCodeScanner.extractOpenableHttpUrl("intent://scan/#Intent;end"))
        assertNull(QrCodeScanner.extractOpenableHttpUrl("file:///sdcard/photo.jpg"))
        assertNull(QrCodeScanner.extractOpenableHttpUrl("https://"))
    }

    @Test
    fun calculateInSampleSize_returnsPowersOfTwoWithinLimit() {
        assertEquals(1, QrCodeScanner.calculateInSampleSize(1280, 960, 2048))
        assertEquals(1, QrCodeScanner.calculateInSampleSize(2048, 1536, 2048))
        assertEquals(2, QrCodeScanner.calculateInSampleSize(4000, 3000, 2048))
        assertEquals(4, QrCodeScanner.calculateInSampleSize(8000, 6000, 2048))
        assertEquals(1, QrCodeScanner.calculateInSampleSize(0, 0, 2048))
    }

    private data class RenderedQr(val pixels: IntArray, val width: Int, val height: Int)

    private fun renderQrPixels(
        content: String,
        size: Int,
        inverted: Boolean = false
    ): RenderedQr {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 4
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val fg = if (inverted) WHITE else BLACK
        val bg = if (inverted) BLACK else WHITE
        val pixels = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (matrix.get(x, y)) fg else bg
        }
        return RenderedQr(pixels, size, size)
    }

    private fun blit(src: RenderedQr, dst: IntArray, dstWidth: Int, offsetX: Int, offsetY: Int) {
        for (y in 0 until src.height) {
            System.arraycopy(
                src.pixels,
                y * src.width,
                dst,
                (offsetY + y) * dstWidth + offsetX,
                src.width
            )
        }
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
