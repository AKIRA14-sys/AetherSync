package com.aethersync.app.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Stage 8 — chat photos. Decodes a gallery/camera photo, applies its
 * EXIF rotation, downscales to [MAX_DIM] on the long edge and compresses
 * to JPEG no larger than [ChatManager.MAX_IMG_BYTES] (the chat blob cap),
 * so every photo fits the existing IMG chunk path. All in memory — the
 * only file on disk is the camera's temp capture, deleted after reading.
 */
object PhotoEncoder {
    /** Longest edge after downscale. */
    private const val MAX_DIM = 1280
    /** Target under the 300 KiB blob cap so the quality ladder has room. */
    private const val TARGET_BYTES = 270 * 1024

    /**
     * Reads [uri] twice (bounds, then pixels) — content streams are not
     * resettable. Returns null when the photo cannot be read/encoded.
     */
    fun fromUri(context: Context, uri: Uri): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val pixels = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, sampleOptions(bounds.outWidth, bounds.outHeight))
            } ?: return null
            finish(pixels, orientationOf(context, uri))
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }

    /** Same pipeline for the camera's temp file. */
    fun fromFile(file: File): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            val pixels = file.inputStream().use {
                BitmapFactory.decodeStream(it, null, sampleOptions(bounds.outWidth, bounds.outHeight))
            } ?: return null
            finish(pixels, orientationOf(file))
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun sampleOptions(width: Int, height: Int): BitmapFactory.Options =
        BitmapFactory.Options().apply { inSampleSize = sampleSize(width, height) }

    /** Power-of-two decimation so the decoded bitmap stays small. */
    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        val longEdge = maxOf(width, height)
        while (longEdge / (sample * 2) >= MAX_DIM) sample *= 2
        return sample
    }

    @Suppress("DEPRECATION") // android.media.ExifInterface: avoids a new dependency
    private fun orientationOf(context: Context, uri: Uri): Int = try {
        context.contentResolver.openInputStream(uri)?.use { orientationOf(it) } ?: 0
    } catch (e: Exception) {
        0
    }

    @Suppress("DEPRECATION")
    private fun orientationOf(file: File): Int = try {
        orientationOf(file.inputStream())
    } catch (e: Exception) {
        0
    }

    @Suppress("DEPRECATION")
    private fun orientationOf(input: InputStream): Int {
        val orientation = ExifInterface(input).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }

    /** Rotate → downscale → quality ladder → enforce the blob cap. */
    private fun finish(source: Bitmap, orientationDeg: Int): ByteArray? {
        var bmp = source
        if (orientationDeg != 0) {
            val matrix = Matrix().apply { postRotate(orientationDeg.toFloat()) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        }
        val longEdge = maxOf(bmp.width, bmp.height)
        if (longEdge > MAX_DIM) {
            val scale = MAX_DIM.toFloat() / longEdge
            bmp = Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
        }
        var quality = 85
        var bytes = compress(bmp, quality)
        while (bytes.size > TARGET_BYTES && quality > 45) {
            quality -= 12
            bytes = compress(bmp, quality)
        }
        var shrink = 0
        while (bytes.size > TARGET_BYTES && shrink < 3 && bmp.width > 320 && bmp.height > 320) {
            shrink++
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * 3) / 4, (bmp.height * 3) / 4, true)
            bytes = compress(bmp, 60)
        }
        return if (bytes.isNotEmpty() && bytes.size <= ChatManager.MAX_IMG_BYTES) bytes else null
    }

    private fun compress(bmp: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }
}
