package com.automata.perception

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

private const val MAX_SIDE = 1024
private const val JPEG_QUALITY = 70

/** Downscales so the long side is at most [MAX_SIDE], then encodes: small enough to send every step. */
fun Bitmap.toFrameJpeg(): ByteArray {
    val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(width, height))
    val scaled = if (scale < 1f) Bitmap.createScaledBitmap(this, (width * scale).toInt(), (height * scale).toInt(), true) else this
    return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
}
