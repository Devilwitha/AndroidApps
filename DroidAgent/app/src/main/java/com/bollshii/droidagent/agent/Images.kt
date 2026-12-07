package com.bollshii.droidagent.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/** An image attached in the chat: the data for Claude and a small preview for the chat. */
class ImageAttachment(val data: ImageData, val preview: Bitmap)

object Images {
    /** Longer edge sent to Claude: larger images are scaled down by the API anyway (and cost more). */
    const val MAX_EDGE = 1568
    const val MAX_PER_MESSAGE = 10
    private const val PREVIEW_EDGE = 360

    /**
     * Reads an image (gallery, camera, shared from another app), turns it upright, scales it to at most
     * [MAX_EDGE] pixels and encodes it as JPEG. Runs on a background thread.
     */
    fun load(ctx: Context, uri: Uri): ImageAttachment {
        val decoded = try {
            decode(ctx, uri)
        } catch (e: Exception) {
            throw IOException("Bild konnte nicht gelesen werden (${e.message ?: e.javaClass.simpleName}).", e)
        }
        val image = scale(decoded, MAX_EDGE).let { if (it.hasAlpha()) onWhite(it) else it }
        val jpeg = ByteArrayOutputStream().use {
            image.compress(Bitmap.CompressFormat.JPEG, 85, it)
            it.toByteArray()
        }
        return ImageAttachment(ImageData("image/jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP)), scale(image, PREVIEW_EDGE))
    }

    private fun decode(ctx: Context, uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder applies the EXIF orientation itself and can decode straight to the target size.
            val source = ImageDecoder.createSource(ctx.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val edge = max(w, h)
                if (edge > MAX_EDGE) {
                    val f = MAX_EDGE.toFloat() / edge
                    decoder.setTargetSize((w * f).roundToInt().coerceAtLeast(1), (h * f).roundToInt().coerceAtLeast(1))
                }
            }
        }
        val resolver = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val bmp = resolver.openInputStream(uri).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("unbekanntes Format")
        val orientation = try {
            resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        } catch (_: Exception) {
            null
        } ?: ExifInterface.ORIENTATION_NORMAL
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
    }

    private fun scale(bmp: Bitmap, maxEdge: Int): Bitmap {
        val edge = max(bmp.width, bmp.height)
        if (edge <= maxEdge) return bmp
        val f = maxEdge.toFloat() / edge
        return Bitmap.createScaledBitmap(bmp, (bmp.width * f).roundToInt().coerceAtLeast(1), (bmp.height * f).roundToInt().coerceAtLeast(1), true)
    }

    /** JPEG has no transparency: transparent areas become white instead of black. */
    private fun onWhite(bmp: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(bmp, 0f, 0f, null)
        }
        return out
    }
}
