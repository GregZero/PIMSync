package fr.pimsync.prototype

import android.util.Base64
import java.security.MessageDigest

/** Contenu binaire d'une ligne de fiche (image d'une fiche d'appel…), gardé à l'octet près. */
object ContactBlob {
    const val PREFIX = "sha256:"
    private val REFERENCE = Regex("$PREFIX[0-9a-f]{64}")

    fun reference(bytes: ByteArray): String =
        PREFIX + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun isReference(blob: String): Boolean = blob.startsWith(PREFIX)

    fun inline(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    fun fromInline(blob: String): ByteArray? = runCatching { Base64.decode(blob, Base64.DEFAULT) }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** Références citées par une fiche du journal. */
    fun referencesIn(payload: String): Set<String> = REFERENCE.findAll(payload.replace("\r\n ", "")).map { it.value }.toSet()
}
