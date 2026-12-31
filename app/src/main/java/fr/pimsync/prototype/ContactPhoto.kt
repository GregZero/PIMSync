package fr.pimsync.prototype

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.provider.ContactsContract
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Photo d'une fiche : lue dans Contacts, réduite pour que le journal (jamais vidé) reste léger, puis réécrite. */
object ContactPhoto {
    private const val MAX_SIDE = 400
    private const val MAX_BYTES = 60 * 1024
    /** Au-delà, l'image est trop grande pour être ouverte sans risque pour la mémoire. */
    private const val MAX_SOURCE_BYTES = 16 * 1024 * 1024

    /** Photo de la fiche en base64, vide s'il n'y en a pas : en grande taille si Android l'a, sinon la vignette. */
    fun read(context: Context, rawContactId: Long, thumbnail: ByteArray?): String {
        if (thumbnail == null) return ""
        val uri = Uri.withAppendedPath(
            ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawContactId),
            ContactsContract.RawContacts.DisplayPhoto.CONTENT_DIRECTORY
        )
        val large = try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { file -> file.createInputStream().use { it.readBytes() } }
        } catch (_: Exception) {
            null // Pas de grande photo pour cette fiche.
        }
        return large?.let(::shrink)?.ifEmpty { null } ?: shrink(thumbnail)
    }

    /** Ramène une photo venue d'un fichier .vcf à la taille du journal ; vide si l'image est illisible. */
    fun normalize(photo: String): String = decode(photo)?.let(::shrink).orEmpty()

    fun decode(photo: String): ByteArray? =
        if (photo.isEmpty()) null else runCatching { Base64.decode(photo, Base64.DEFAULT) }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun bitmap(photo: String): Bitmap? = decode(photo)?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }

    /** Empreinte de la vignette rangée par Android : tant qu'elle ne change pas, la photo n'a pas été modifiée ici. */
    fun fingerprint(thumbnail: ByteArray?): String =
        if (thumbnail == null) "" else MessageDigest.getInstance("SHA-256").digest(thumbnail).take(12).joinToString("") { "%02x".format(it) }

    private fun shrink(bytes: ByteArray): String {
        if (bytes.size > MAX_SOURCE_BYTES) return ""
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val side = maxOf(bounds.outWidth, bounds.outHeight)
        if (side <= 0) return ""
        if (bounds.outMimeType == "image/jpeg" && side <= MAX_SIDE && bytes.size <= MAX_BYTES) return encode(bytes)
        var sample = 1
        while (side / (sample * 2) >= MAX_SIDE) sample *= 2
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return ""
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(source.width, source.height))
        val scaled = Bitmap.createScaledBitmap(source, maxOf(1, (source.width * scale).toInt()), maxOf(1, (source.height * scale).toInt()), true)
        // Le JPEG n'a pas de transparence : sans fond, elle deviendrait noire.
        val flat = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(scaled, 0f, 0f, null) }
        for (quality in listOf(82, 65, 45)) {
            val out = ByteArrayOutputStream()
            flat.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_BYTES || quality == 45) return encode(out.toByteArray())
        }
        return ""
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
