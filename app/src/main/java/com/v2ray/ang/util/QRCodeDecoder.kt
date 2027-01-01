package com.v2ray.ang.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import java.util.EnumMap

/**
 * QR code decoder utility.
 */
object QRCodeDecoder {
    val HINTS: MutableMap<DecodeHintType, Any?> = EnumMap(DecodeHintType::class.java)

    /**
     * Creates a QR code bitmap from the given text.
     *
     * @param text The text to encode in the QR code.
     * @param size The size of the QR code bitmap.
     * @return The generated QR code bitmap, or null if an error occurs.
     */
    /** Hybrid TV-only rendering; preserve QR structure and full quiet zone. */
    fun createHybridQRCode(text: String, size: Int = 800): Bitmap? {
        val styled = runCatching {
            val encoded = com.google.zxing.qrcode.encoder.Encoder.encode(
                text,
                com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M,
                mapOf(EncodeHintType.CHARACTER_SET to Charsets.UTF_8.name()),
            )
            val matrix = requireNotNull(encoded.matrix)
            val n = matrix.width
            val module = size / (n + 8)
            require(module >= 4)
            val start = (size - n * module) / 2
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
            }
            val centers = encoded.version.alignmentPatternCenters
            fun structural(x: Int, y: Int): Boolean {
                if ((x < 9 && y < 9) || (x >= n - 8 && y < 9) || (x < 9 && y >= n - 8)) return true
                if (x == 6 || y == 6 || x == 8 || y == 8) return true
                if (encoded.version.versionNumber >= 7 &&
                    ((x >= n - 11 && y < 6) || (y >= n - 11 && x < 6))) return true
                return centers.any { cx -> centers.any { cy ->
                    kotlin.math.abs(x - cx) <= 2 && kotlin.math.abs(y - cy) <= 2
                } }
            }
            val radius = module * 0.46f
            val inset = module * 0.07f
            for (y in 0 until n) for (x in 0 until n) {
                if (matrix.get(x, y).toInt() != 1) continue
                val l = (start + x * module).toFloat()
                val t = (start + y * module).toFloat()
                val r = l + module
                val b = t + module
                if (structural(x, y)) {
                    canvas.drawRect(l, t, r, b, paint)
                } else {
                    canvas.drawRoundRect(l + inset, t + inset, r - inset, b - inset, radius, radius, paint)
                }
            }
            val decoded = syncDecodeQRCode(bitmap) ?: runCatching {
                val pixels = IntArray(size * size)
                bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
                val source = RGBLuminanceSource(size, size, pixels)
                QRCodeReader().decode(BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)), HINTS).text
            }.getOrNull()
            if (decoded == text) {
                android.util.Log.i("SkryonQrStyle", "Hybrid renderer verified")
                bitmap
            } else {
                android.util.Log.w("SkryonQrStyle", "Hybrid verification failed; using standard QR")
                bitmap.recycle()
                null
            }
        }.getOrNull()
        return styled ?: createQRCode(text, size)
    }

    fun createQRCode(text: String, size: Int = 800): Bitmap? {
        return runCatching {
            val hints = mapOf(EncodeHintType.CHARACTER_SET to Charsets.UTF_8)
            val bitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            val pixels = IntArray(size * size) { i ->
                if (bitMatrix.get(i % size, i / size)) 0xff000000.toInt() else 0xffffffff.toInt()
            }
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, size, 0, 0, size, size)
            }
        }.getOrNull()
    }

    /**
     * Decodes a QR code from a local image file. This method is time-consuming and should be called in a background thread.
     *
     * @param picturePath The local path of the image file to decode.
     * @return The content of the QR code, or null if decoding fails.
     */
    fun syncDecodeQRCode(picturePath: String): String? {
        return syncDecodeQRCode(getDecodeAbleBitmap(picturePath))
    }

    /**
     * Decodes a QR code from a bitmap. This method is time-consuming and should be called in a background thread.
     *
     * @param bitmap The bitmap to decode.
     * @return The content of the QR code, or null if decoding fails.
     */
    fun syncDecodeQRCode(bitmap: Bitmap?): String? {
        return bitmap?.let {
            runCatching {
                val pixels = IntArray(it.width * it.height).also { array ->
                    it.getPixels(array, 0, it.width, 0, 0, it.width, it.height)
                }
                val source = RGBLuminanceSource(it.width, it.height, pixels)
                val qrReader = QRCodeReader()

                try {
                    qrReader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), HINTS).text
                } catch (e: NotFoundException) {
                    qrReader.decode(BinaryBitmap(GlobalHistogramBinarizer(source.invert())), HINTS).text
                }
            }.getOrNull()
        }
    }

    /**
     * Converts a local image file to a bitmap that can be decoded as a QR code. The image is compressed to avoid being too large.
     *
     * @param picturePath The local path of the image file.
     * @return The decoded bitmap, or null if an error occurs.
     */
    private fun getDecodeAbleBitmap(picturePath: String): Bitmap? {
        return try {
            val options = BitmapFactory.Options()
            options.inJustDecodeBounds = true
            BitmapFactory.decodeFile(picturePath, options)
            var sampleSize = options.outHeight / 400
            if (sampleSize <= 0) {
                sampleSize = 1
            }
            options.inSampleSize = sampleSize
            options.inJustDecodeBounds = false
            BitmapFactory.decodeFile(picturePath, options)
        } catch (e: Exception) {
            null
        }
    }

    init {
        // Keep decoding hints focused on QR codes and enable TRY_HARDER + UTF-8 charset for better success rate.
        HINTS[DecodeHintType.TRY_HARDER] = true
        HINTS[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        HINTS[DecodeHintType.CHARACTER_SET] = Charsets.UTF_8.name()
    }
}
