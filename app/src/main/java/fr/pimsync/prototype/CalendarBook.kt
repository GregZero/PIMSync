package fr.pimsync.prototype

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Un agenda partagé par le journal (objet `pimsync-calendar-*`). Le nom reste lisible par tous les appareils ;
 * pour un agenda privé, [salt] et [check] permettent de vérifier le mot de passe sans le stocker.
 */
data class CalendarDef(val objectId: String, val name: String, val color: Int, val salt: String = "", val check: String = "") {
    val isPrivate: Boolean get() = salt.isNotEmpty()
}

/** Ce que fait cet appareil d'un agenda : réglage local, jamais synchronisé. */
enum class CalendarMode(val label: String, val explanation: String) {
    EDITABLE("modifiable", "Tu peux ajouter et changer des événements dans les applications du téléphone"),
    READ_ONLY("lecture seule", "Tu vois les événements dans les applications du téléphone, sans pouvoir les changer"),
    HIDDEN("masqué", "L’agenda n’apparaît pas dans les applications du téléphone")
}

object CalendarDefs {
    const val PREFIX = "pimsync-calendar-"
    /** Agenda d'origine (« PIMSync ») : existe même sans objet dans le journal. */
    const val DEFAULT_ID = "pimsync-calendar-default"
    const val DEFAULT_COLOR = 0xFF2F6FDB.toInt()
    val COLORS = listOf(
        "Bleu" to 0xFF2F6FDB.toInt(), "Vert" to 0xFF2E9E5B.toInt(), "Rouge" to 0xFFD93F3F.toInt(), "Orange" to 0xFFE8892B.toInt(),
        "Violet" to 0xFF8A4FD1.toInt(), "Rose" to 0xFFD94F9A.toInt(), "Gris" to 0xFF707780.toInt(), "Turquoise" to 0xFF1E9AA8.toInt()
    )

    fun default() = CalendarDef(DEFAULT_ID, "PIMSync", DEFAULT_COLOR)

    fun encode(def: CalendarDef): String = org.json.JSONObject().apply {
        put("name", def.name); put("color", def.color)
        if (def.isPrivate) { put("salt", def.salt); put("check", def.check) }
    }.toString()

    /** Définition actuelle de l'agenda, la même sur tous les appareils ; null s'il est supprimé ou inconnu. */
    fun current(objectId: String, inspection: fr.pimsync.engine.ObjectInspection?): CalendarDef? {
        val payload = inspection?.let(CalendarProtection::payloads).orEmpty().firstOrNull()
        val known = payload?.let { runCatching { decode(objectId, it) }.getOrNull() }
        return known ?: if (objectId == DEFAULT_ID && inspection?.state !is fr.pimsync.engine.ObjectState.Deleted) default() else null
    }

    fun decode(objectId: String, payload: String): CalendarDef {
        val json = org.json.JSONObject(payload)
        return CalendarDef(objectId, json.optString("name").ifBlank { "Agenda" }, json.optInt("color", DEFAULT_COLOR),
            json.optString("salt"), json.optString("check"))
    }
}

/** Chiffrement des agendas privés : PBKDF2 (mot de passe → clé), puis AES-GCM pour chaque événement. */
object CalendarCrypto {
    private const val ITERATIONS = 60_000
    private const val CHECK_TEXT = "pimsync-check"
    // Hexadécimal plutôt que java.util.Base64 (absent avant Android 8, et l'appli démarre à Android 6).
    private object b64e { fun encodeToString(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) } }
    private object b64d {
        fun decode(text: String): ByteArray {
            require(text.length % 2 == 0 && text.all { it in '0'..'9' || it in 'a'..'f' }) { "Format hexadécimal invalide" }
            return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }

    fun newSalt(): String = b64e.encodeToString(ByteArray(16).also(SecureRandom()::nextBytes))

    fun deriveKey(password: String, salt: String, iterations: Int = ITERATIONS): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(password.toCharArray(), b64d.decode(salt), iterations, 256)).encoded

    /** Témoin à mettre dans la définition de l'agenda : seul le bon mot de passe le déchiffre. */
    fun checkValue(key: ByteArray): String = encrypt(key, CHECK_TEXT)

    fun matches(key: ByteArray, check: String): Boolean = runCatching { decrypt(key, check) == CHECK_TEXT }.getOrDefault(false)

    /** « iv:texte chiffré », en hexadécimal. */
    fun encrypt(key: ByteArray, plain: String): String = encrypt(key, plain, ByteArray(12).also(SecureRandom()::nextBytes))

    /** Même clé et même texte : même résultat. Deux appareils qui font la même écriture chacun de son côté ne se croisent pas. */
    fun encryptSame(key: ByteArray, plain: String): String = encrypt(key, plain, javax.crypto.Mac.getInstance("HmacSHA256")
        .apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal("pimsync-iv:$plain".toByteArray(Charsets.UTF_8)).copyOf(12))

    private fun encrypt(key: ByteArray, plain: String, iv: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return b64e.encodeToString(iv) + ":" + b64e.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    fun decrypt(key: ByteArray, text: String): String {
        val (iv, data) = text.split(':', limit = 2).also { require(it.size == 2) { "Format chiffré invalide" } }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, b64d.decode(iv)))
        return String(cipher.doFinal(b64d.decode(data)), Charsets.UTF_8)
    }

    fun keyToText(key: ByteArray): String = b64e.encodeToString(key)
    fun keyFromText(text: String): ByteArray = b64d.decode(text)
}

/**
 * Charge utile d'un événement dans le journal : iCalendar en clair avec `X-PIMSYNC-CALENDAR`,
 * ou « PIMSYNC-ENC1:<agenda>:<iv>:<chiffré> » pour un agenda privé (l'agenda reste lisible pour le tri).
 */
object EventPayload {
    private const val ENC = "PIMSYNC-ENC1:"
    private val CALENDAR_LINE = Regex("(?m)^X-PIMSYNC-CALENDAR:([A-Za-z0-9._-]+)\\r?$")

    fun wrap(calendarId: String, series: PimEventSeries, key: ByteArray?, stampMillis: Long = System.currentTimeMillis()): String {
        val ics = ICalendarCodec.encode(series, stampMillis, calendarId)
        return if (key == null) ics else ENC + calendarId + ":" + CalendarCrypto.encrypt(key, ics)
    }

    /** Chiffre telle quelle une charge utile en clair (mot de passe ajouté après la création de l'agenda). */
    fun encryptClear(payload: String, key: ByteArray, same: Boolean = false): String {
        require(!isEncrypted(payload)) { "Événement déjà chiffré" }
        return ENC + calendarOf(payload) + ":" + if (same) CalendarCrypto.encryptSame(key, payload) else CalendarCrypto.encrypt(key, payload)
    }

    /** Charge utile en clair, ou null si la clé n'est pas la bonne. */
    fun decryptToClear(payload: String, key: ByteArray): String? =
        if (!isEncrypted(payload)) payload
        else runCatching { CalendarCrypto.decrypt(key, payload.removePrefix(ENC).substringAfter(':')) }.getOrNull()
            ?.takeIf { calendarOf(it) == calendarOf(payload) }

    fun isEncrypted(payload: String) = payload.startsWith(ENC)

    fun calendarOf(payload: String): String =
        if (isEncrypted(payload)) payload.removePrefix(ENC).substringBefore(':')
        else CALENDAR_LINE.find(payload)?.groupValues?.get(1) ?: CalendarDefs.DEFAULT_ID

    /** Null si l'agenda est privé et que cet appareil n'a pas la clé (ou une clé fausse). */
    fun unwrap(payload: String, keyFor: (String) -> ByteArray?): PimEventSeries? {
        if (!isEncrypted(payload)) return ICalendarCodec.decodeOne(payload)
        val key = keyFor(calendarOf(payload)) ?: return null
        val cipherText = payload.removePrefix(ENC).substringAfter(':')
        return runCatching { ICalendarCodec.decodeOne(CalendarCrypto.decrypt(key, cipherText)) }.getOrNull()
    }
}
