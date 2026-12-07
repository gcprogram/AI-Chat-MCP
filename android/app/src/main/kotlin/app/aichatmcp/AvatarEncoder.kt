package app.aichatmcp

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import app.aichatmcp.core.EmbeddedAvatar
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Macht aus einem gewählten Bild das eingebettete Avatar-Bild: quadratisch zugeschnitten, JPEG in Base64, höchstens 100 KB (512 bis 768 Pixel). */
object AvatarEncoder {
    fun encode(resolver: ContentResolver, uri: Uri, budgetBytes: Int = EmbeddedAvatar.BUDGET_BYTES): String? =
        encode({ resolver.openInputStream(uri) }, budgetBytes)

    /** Bild aus dem Speicher (z. B. das PNG einer Charakterkarte). */
    fun encode(bytes: ByteArray, budgetBytes: Int = EmbeddedAvatar.BUDGET_BYTES): String? = encode({ bytes.inputStream() }, budgetBytes)

    private fun encode(open: () -> InputStream?, budgetBytes: Int): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val top = EmbeddedAvatar.SIZES.first()
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= top && bounds.outHeight / (sample * 2) >= top) sample *= 2 // große Bilder schon beim Laden verkleinern
        val decoded = open()?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val side = minOf(decoded.width, decoded.height)
        val square = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)
        val jpeg = EmbeddedAvatar.fit(side, budgetBytes) { size, quality ->
            val scaled = Bitmap.createScaledBitmap(square, size, size, true)
            val flat = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888) // Transparenz auf Weiß, JPEG kennt sie nicht
            Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(scaled, 0f, 0f, null) }
            ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        }
        return EmbeddedAvatar.encode(jpeg)
    }

    /** PNG für eine Charakterkarte: das eingebettete Bild, sonst die Bilddatei, sonst eine einfarbige Fläche (512 Pixel). */
    fun cardPng(avatarData: String, file: java.io.File?): ByteArray {
        val bitmap = EmbeddedAvatar.decode(avatarData)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            ?: file?.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
            ?: Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 110, 140)) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
