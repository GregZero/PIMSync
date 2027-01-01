package fr.pimsync.prototype

import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationProof
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** Signatures du dossier Commun : elles prouvent qui a écrit, puisque tout le monde peut déposer un fichier dans ce dossier. */
object SharedKeys {
    /** Paire de clés en hexadécimal. */
    data class Pair(val publicKey: String, val privateKey: String)

    private const val CURVE = "secp256r1"
    private const val ALGORITHM = "SHA256withECDSA"
    private const val EDIT_ITERATIONS = 200_000
    const val MIN_PASSWORD = 8

    fun generate(): Pair {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(CURVE)) }.generateKeyPair()
        return Pair(CalendarCrypto.keyToText(pair.public.encoded), CalendarCrypto.keyToText(pair.private.encoded))
    }

    /** Identifiant d'une personne : l'empreinte de sa clé publique. Personne d'autre ne peut donc signer à ce nom. */
    fun ownerId(publicKey: String): String = hash(publicKey).take(32)

    fun hash(text: String): String =
        CalendarCrypto.keyToText(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    fun sign(operation: Operation, keys: Pair, sources: List<String>): Operation {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(CalendarCrypto.keyFromText(keys.privateKey)))
        val signature = Signature.getInstance(ALGORITHM).apply { initSign(key); update(content(operation, sources)) }.sign()
        return operation.copy(proof = OperationProof(keys.publicKey, CalendarCrypto.keyToText(signature), sources))
    }

    fun verify(operation: Operation): Boolean {
        val proof = operation.proof ?: return false
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(CalendarCrypto.keyFromText(proof.signer)))
            Signature.getInstance(ALGORITHM).run { initVerify(key); update(content(operation, proof.sources)); verify(CalendarCrypto.keyFromText(proof.signature)) }
        }.getOrDefault(false)
    }

    /** Tout ce que dit l'opération, chaque champ précédé de sa longueur : deux opérations différentes ne donnent jamais les mêmes octets. */
    private fun content(operation: Operation, sources: List<String>): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).apply {
            fun text(value: String?) {
                if (value == null) { writeInt(-1); return }
                val encoded = value.toByteArray(Charsets.UTF_8)
                writeInt(encoded.size)
                write(encoded)
            }
            text("pimsync-commun-v1")
            writeInt(operation.schemaVersion)
            listOf(operation.operationId, operation.deviceId, operation.objectId, operation.kind.name).forEach(::text)
            writeInt(operation.version.counters.size)
            operation.version.counters.toSortedMap().forEach { (device, counter) -> text(device); writeLong(counter) }
            text(operation.payload)
            writeLong(operation.createdAtMillis)
            writeInt(sources.size)
            sources.forEach(::text)
        }
    }.toByteArray()

    // --- Mot de passe de modification ---

    /** Nouvelle paire de clés, dont la clé privée n'est lisible qu'avec [password]. */
    fun lock(password: String): EditLock {
        val pair = generate()
        val salt = CalendarCrypto.newSalt()
        return EditLock(pair.publicKey, salt, CalendarCrypto.encrypt(CalendarCrypto.deriveKey(password, salt, EDIT_ITERATIONS), pair.privateKey))
    }

    /** Pour un agenda protégé : son propre mot de passe, donc sa clé de lecture, ouvre aussi la clé de modification. */
    fun lockWith(readKey: ByteArray): EditLock = generate().let { EditLock(it.publicKey, "", CalendarCrypto.encrypt(readKey, it.privateKey)) }

    fun unlockWith(lock: EditLock, readKey: ByteArray): Pair? =
        if (!lock.usesReadKey) null else runCatching { Pair(lock.publicKey, CalendarCrypto.decrypt(readKey, lock.sealed)) }.getOrNull()

    /** Clé de modification, ou null si le mot de passe est faux. */
    fun unlock(lock: EditLock, password: String): Pair? = runCatching {
        Pair(lock.publicKey, CalendarCrypto.decrypt(CalendarCrypto.deriveKey(password, lock.salt, EDIT_ITERATIONS), lock.sealed))
    }.getOrNull()
}

/** Droit de modifier, donné par mot de passe : tout le monde voit ce verrou, seul le mot de passe ouvre la clé qui signe. */
data class EditLock(val publicKey: String, val salt: String, val sealed: String) {
    /** Ouvert par le mot de passe de l'agenda protégé, et non par un mot de passe à part. */
    val usesReadKey: Boolean get() = salt.isEmpty()

    fun toJson() = org.json.JSONObject().apply { put("key", publicKey); put("salt", salt); put("sealed", sealed) }

    companion object {
        fun from(json: org.json.JSONObject?): EditLock? =
            json?.let { EditLock(it.getString("key"), it.getString("salt"), it.getString("sealed")) }
    }
}
