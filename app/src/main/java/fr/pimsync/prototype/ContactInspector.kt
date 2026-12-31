package fr.pimsync.prototype

import android.content.Context
import android.database.Cursor
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract

/**
 * Montre comment Android range un contact : types de données, colonnes remplies et tailles, sans jamais donner les
 * valeurs. Sert à comprendre une donnée que PIMSync ne synchronise pas ; le compte-rendu peut être envoyé sans gêne.
 */
object ContactInspector {
    fun describe(context: Context, contact: Uri): String {
        val resolver = context.contentResolver
        val contactId = resolver.query(contact, arrayOf(ContactsContract.Contacts._ID), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return "Contact introuvable."
        val raws = resolver.query(
            ContactsContract.RawContacts.CONTENT_URI, arrayOf(ContactsContract.RawContacts._ID, ContactsContract.RawContacts.ACCOUNT_TYPE,
                ContactsContract.RawContacts.DIRTY, ContactsContract.RawContacts.VERSION, ContactsContract.RawContacts.SYNC2),
            "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0", arrayOf(contactId.toString()), null
        )?.use { buildList { while (it.moveToNext()) add(it.getLong(0) to it.getString(1).orEmpty().ifEmpty { "du téléphone" } +
                // De quoi savoir si PIMSync a déjà vu la dernière modification.
                (if (it.getString(1) == PimSyncAccount.ACCOUNT_TYPE) " (${if (it.getInt(2) != 0) "à envoyer" else "envoyée"}, " +
                    "modification ${it.getLong(3)}, format ${it.getString(4)?.substringBefore(':') ?: "ancien"})" else "")) } }.orEmpty()
        return raws.joinToString("\n\n") { (id, type) -> "Fiche $type\n" + rows(context, id) }
            .ifEmpty { "Ce contact n’a aucune fiche." }
    }

    private fun rows(context: Context, rawContactId: Long): String {
        val columns = (1..15).map { "data$it" }
        return context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            (listOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.IS_PRIMARY, ContactsContract.Data.IS_SUPER_PRIMARY) + columns).toTypedArray(),
            "${ContactsContract.Data.RAW_CONTACT_ID} = ?", arrayOf(rawContactId.toString()), ContactsContract.Data._ID
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val filled = (1..15).mapNotNull { column -> content(cursor, column + 2)?.let { "$column : $it" } }
                    val primary = if (cursor.getInt(2) != 0) " (par défaut)" else if (cursor.getInt(1) != 0) " (principale)" else ""
                    add("• ${ContactCardFields.typeName(cursor.getString(0).orEmpty())} [${cursor.getString(0)}]$primary\n   ${filled.joinToString(" ; ")}")
                }
            }.joinToString("\n")
        }.orEmpty().ifEmpty { "(vide)" }
    }

    private fun content(cursor: Cursor, index: Int): String? = runCatching {
        if (cursor.getType(index) == Cursor.FIELD_TYPE_BLOB) blob(cursor.getBlob(index))
        else cursor.getString(index)?.takeIf(String::isNotEmpty)?.let { text(it, showNumber = index > 3) }
    }.getOrElse { "illisible (${it.javaClass.simpleName})" }

    private fun blob(bytes: ByteArray): String {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        return if (size.outWidth > 0) "image ${size.outWidth} × ${size.outHeight}, ${bytes.size} octets" else "binaire, ${bytes.size} octets"
    }

    /** Nature d'un texte, sans son contenu. [showNumber] : un petit nombre est un type ; dans la première colonne, ce serait un numéro court. */
    fun text(value: String, showNumber: Boolean = false): String = when {
        value.contains("://") -> "adresse ${value.substringBefore("://").take(20)}://"
        value.startsWith("/") -> "chemin de fichier"
        showNumber && value.all(Char::isDigit) && value.length < 6 -> "nombre $value"
        value.all { it.isDigit() } -> "nombre"
        else -> "texte, ${value.length} caractères"
    }
}
