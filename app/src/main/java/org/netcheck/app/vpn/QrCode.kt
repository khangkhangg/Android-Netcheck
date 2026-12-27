package org.netcheck.app.vpn

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader

/** Text of the QR code in a picture. Null when [bytes] is no picture. Throws [BadSetup] when it has no code. */
internal fun readQrCode(bytes: ByteArray): String? {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
    val longest = maxOf(size.outWidth, size.outHeight)
    if (longest <= 0) return null
    // Large photos often work better small, because the camera's noise goes away.
    for (goal in listOf(1600, 800, 3000)) {
        val options = BitmapFactory.Options().apply {
            inSampleSize = generateSequence(1) { it * 2 }.first { longest / it <= goal }
        }
        val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        decode(source(picture))?.let { return it }
    }
    throw BadSetup("No QR code found. Take the photo closer, with the whole code in the picture.")
}

private fun source(picture: Bitmap): LuminanceSource {
    val pixels = IntArray(picture.width * picture.height)
    picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
    return RGBLuminanceSource(picture.width, picture.height, pixels)
}

private fun decode(source: LuminanceSource): String? {
    val hints = mapOf(DecodeHintType.TRY_HARDER to true)
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    return try {
        QRCodeReader().decode(bitmap, hints).text
    } catch (_: ReaderException) {
        try { QRCodeMultiReader().decodeMultiple(bitmap, hints).firstOrNull()?.text } catch (_: NotFoundException) { null }
    }
}
