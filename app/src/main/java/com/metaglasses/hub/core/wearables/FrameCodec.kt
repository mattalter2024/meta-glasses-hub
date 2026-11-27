package com.metaglasses.hub.core.wearables

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * High-speed video frame utilities shared by all Meta Glasses Hub applets:
 * - Fast direct I420 -> ARGB_8888 Bitmap conversion for smooth glasses POV preview
 * - On-demand JPEG encoding for Gemini Vision QA, Gemini Live 1 FPS, and Grocery POV Scans
 */
object FrameCodec {

    fun i420BufferToBitmapFast(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        maxEdge: Int = 720
    ): Bitmap? {
        if (width <= 1 || height <= 1) return null
        val dup = buffer.duplicate()
        dup.rewind()
        val ySize = width * height
        val expectedSize = ySize + (ySize / 2)
        if (dup.remaining() < expectedSize) return null

        val i420 = ByteArray(expectedSize)
        dup.get(i420)

        val step = if (maxOf(width, height) > maxEdge) 2 else 1
        val outW = (width + step - 1) / step
        val outH = (height + step - 1) / step
        val pixels = i420ToArgbPixels(i420, width, height, step)
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    fun i420ToArgbPixels(
        i420: ByteArray,
        width: Int,
        height: Int,
        step: Int = 1
    ): IntArray {
        val outW = (width + step - 1) / step
        val outH = (height + step - 1) / step
        val pixels = IntArray(outW * outH)

        val ySize = width * height
        val chromaW = width / 2
        val uPlaneOffset = ySize
        val vPlaneOffset = ySize + (ySize / 4)

        var outIdx = 0
        var y = 0
        while (y < height) {
            val yRow = y * width
            val uvRow = (y shr 1) * chromaW
            var x = 0
            while (x < width) {
                val yVal = (i420[yRow + x].toInt() and 0xFF) - 16
                val uvIdx = uvRow + (x shr 1)
                val uVal = (i420[uPlaneOffset + uvIdx].toInt() and 0xFF) - 128
                val vVal = (i420[vPlaneOffset + uvIdx].toInt() and 0xFF) - 128

                val y1192 = 1192 * (if (yVal < 0) 0 else yVal)
                var r = (y1192 + 1634 * vVal) shr 10
                var g = (y1192 - 833 * vVal - 400 * uVal) shr 10
                var b = (y1192 + 2066 * uVal) shr 10

                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255

                pixels[outIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                x += step
            }
            y += step
        }
        return pixels
    }

    fun bitmapToJpeg(
        source: Bitmap,
        maxEdge: Int = 768,
        jpegQuality: Int = 78
    ): ByteArray {
        val scaled = scaleBitmapIfNeeded(source, maxEdge)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
        if (scaled != source) scaled.recycle()
        return out.toByteArray()
    }

    fun downscaleBitmapToJpeg(
        source: Bitmap,
        maxEdge: Int = 1024,
        jpegQuality: Int = 82
    ): Pair<ByteArray, Bitmap> {
        val scaled = scaleBitmapIfNeeded(source, maxEdge)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
        return out.toByteArray() to scaled
    }

    fun renderMockPovBitmap(label: String = "Ray-Ban Meta (Mock POV)"): Bitmap {
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(18, 28, 42))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
        }
        canvas.drawText(label, 56f, 210f, paint)
        paint.textSize = 22f
        paint.color = Color.rgb(74, 222, 128)
        canvas.drawText("Simulated non-display glasses camera frame", 56f, 260f, paint)
        return bmp
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxEdge) return bitmap
        val ratio = maxEdge.toFloat() / longest.toFloat()
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}
