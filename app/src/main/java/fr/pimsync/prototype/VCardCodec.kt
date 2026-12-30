package fr.pimsync.prototype

/** Contact data shared in PIMSync's append-only journal using the vCard 3.0 format. */
data class PimContactCard(
    val displayName: String,
    /** Kept for the prototype UI; structured values below retain their labels and types. */
    val phones: List<String>,
    val emails: List<String>,
    val name: PimStructuredName = PimStructuredName(),
    val typedPhones: List<PimLabeledValue> = emptyList(),
    val typedEmails: List<PimLabeledValue> = emptyList(),
    val addresses: List<PimPostalAddress> = emptyList(),
    val organization: String = "",
    val department: String = "",
    val jobTitle: String = "",
    val birthday: String = "",
    val notes: List<String> = emptyList(),
    val websites: List<PimLabeledValue> = emptyList(),
    val categories: List<String> = emptyList(),
    /** Image JPEG encodée en base64, vide sans photo. */
    val photo: String = "",
    val extras: List<PimExtraRow> = emptyList()
)

/**
 * Ligne de la fiche sans équivalent simple en vCard 3.0 (surnom, relation, messagerie, autre date…), gardée telle
 * qu'Android la range : type de donnée et colonnes DATA1 à DATA10.
 */
data class PimExtraRow(val mimeType: String, val columns: Map<Int, String>)

data class PimStructuredName(
    val family: String = "",
    val given: String = "",
    val additional: String = "",
    val prefix: String = "",
    val suffix: String = ""
)

/** [androidType] : type Android précis (télécopie, principal…) quand [type] ne sait dire que « other ». */
data class PimLabeledValue(val value: String, val type: String = "other", val label: String = "", val androidType: Int? = null)

data class PimPostalAddress(
    val type: String = "other",
    val label: String = "",
    val poBox: String = "",
    val extended: String = "",
    val street: String = "",
    val city: String = "",
    val region: String = "",
    val postcode: String = "",
    val country: String = ""
) {
    val formatted: String
        get() = listOf(poBox, extended, street, city, region, postcode, country)
            .filter(String::isNotBlank).joinToString(", ")
}

object VCardCodec {
    /** Écrit depuis la version 0.3 : adresses dans le bon ordre, photo et champs supplémentaires présents s'ils existent. */
    private const val FORMAT_LINE = "X-PIMSYNC-FORMAT"
    private const val NO_NAME = "X-PIMSYNC-NO-NAME"
    private const val EXTRA = "X-PIMSYNC-DATA"
    private const val ANDROID_TYPE = "X-PIMSYNC-TYPE"
    private const val EXTRA_COLUMNS = 10

    /** Lignes supplémentaires acceptées : le journal ne doit pas pouvoir écrire n'importe quel type de donnée dans Contacts. */
    val EXTRA_TYPES = setOf(
        "vnd.android.cursor.item/nickname", "vnd.android.cursor.item/im", "vnd.android.cursor.item/relation",
        "vnd.android.cursor.item/contact_event", "vnd.android.cursor.item/sip_address", "vnd.android.cursor.item/organization"
    )

    /** Vrai pour une fiche écrite par une version de PIMSync antérieure à la 0.3. */
    fun isLegacy(payload: String): Boolean = !payload.contains("\n$FORMAT_LINE:")

    fun encode(card: PimContactCard): String = buildString {
        append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
        append("$FORMAT_LINE:2\r\n")
        // FN est obligatoire en vCard : une fiche sans nom (société, numéro seul) y met ce qui l'identifie.
        val fallback = listOf(card.organization, card.phones.firstOrNull().orEmpty(), card.typedPhones.firstOrNull()?.value.orEmpty(),
            card.emails.firstOrNull().orEmpty(), "Contact sans nom").first(String::isNotBlank)
        append("FN:${escape(card.displayName.ifBlank { fallback })}\r\n")
        if (card.displayName.isBlank()) append("$NO_NAME:1\r\n")
        val name = card.name
        if (listOf(name.family, name.given, name.additional, name.prefix, name.suffix).any(String::isNotBlank)) {
            append("N:${listOf(name.family, name.given, name.additional, name.prefix, name.suffix).joinToString(";") { escape(it) }}\r\n")
        } else if (card.displayName.isNotBlank()) {
            // Backward compatibility for contacts created by early PIMSync versions.
            append("N:${escape(card.displayName)};;;;\r\n")
        }
        val phoneValues = card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } }
        phoneValues.forEach { append(labeledLine("TEL", it)) }
        val emailValues = card.typedEmails.ifEmpty { card.emails.map { PimLabeledValue(it) } }
        emailValues.forEach { append(labeledLine("EMAIL", it)) }
        card.addresses.forEach { address ->
            append("ADR;TYPE=${parameter(address.type)}")
            if (address.label.isNotBlank()) append(";X-ABLABEL=\"${quoteParameter(address.label)}\"")
            append(":")
            append(listOf(address.poBox, address.extended, address.street, address.city, address.region, address.postcode, address.country)
                .joinToString(";") { escape(it) })
            append("\r\n")
        }
        if (card.organization.isNotBlank() || card.department.isNotBlank()) {
            append("ORG:${listOf(card.organization, card.department).joinToString(";") { escape(it) }}\r\n")
        }
        if (card.jobTitle.isNotBlank()) append("TITLE:${escape(card.jobTitle)}\r\n")
        if (card.birthday.isNotBlank()) append("BDAY:${escape(card.birthday)}\r\n")
        card.notes.forEach { append("NOTE:${escape(it)}\r\n") }
        card.websites.forEach { append(labeledLine("URL", it)) }
        if (card.categories.isNotEmpty()) append("CATEGORIES:${card.categories.joinToString(",") { escape(it) }}\r\n")
        card.extras.filter { it.mimeType in EXTRA_TYPES }.forEach { extra ->
            append("$EXTRA:${escape(extra.mimeType)};${(1..EXTRA_COLUMNS).joinToString(";") { escape(extra.columns[it].orEmpty()) }}\r\n")
        }
        if (card.photo.isNotEmpty()) {
            append("PHOTO;ENCODING=b;TYPE=JPEG:\r\n")
            card.photo.chunked(74).forEach { append(' ').append(it).append("\r\n") }
        }
        append("END:VCARD\r\n")
    }

    fun decode(value: String): PimContactCard {
        val folded = mutableListOf<StringBuilder>()
        value.replace("\r\n", "\n").replace('\r', '\n').lineSequence().forEach { line ->
            if ((line.startsWith(" ") || line.startsWith("\t")) && folded.isNotEmpty()) {
                folded.last().append(line, 1, line.length)
            } else if (line.isNotBlank()) folded += StringBuilder(line)
        }
        val lines = folded.map(StringBuilder::toString)
        var displayName = ""
        var name = PimStructuredName()
        val phones = mutableListOf<PimLabeledValue>()
        val emails = mutableListOf<PimLabeledValue>()
        val addresses = mutableListOf<PimPostalAddress>()
        var organization = ""
        var department = ""
        var jobTitle = ""
        var birthday = ""
        val notes = mutableListOf<String>()
        val websites = mutableListOf<PimLabeledValue>()
        val categories = mutableListOf<String>()
        var photo = ""
        var unnamed = false
        val extras = mutableListOf<PimExtraRow>()

        for (line in lines) {
            val separator = indexOfUnquoted(line, ':')
            if (separator < 1) continue
            val head = line.substring(0, separator)
            val headParts = splitUnquoted(head, ';')
            val property = headParts.first().substringAfterLast('.').uppercase()
            val params = mutableMapOf<String, String>()
            headParts.drop(1).forEach { parameter ->
                val index = parameter.indexOf('=')
                if (index > 0) {
                    val key = parameter.substring(0, index).uppercase()
                    val parameterValue = parameterValue(parameter.substring(index + 1))
                    // Other applications repeat TYPE (TYPE=CELL;TYPE=VOICE): keep every value.
                    params[key] = if (key == "TYPE" && key in params) "${params[key]},$parameterValue" else parameterValue
                }
            }
            val raw = line.substring(separator + 1)
            when (property) {
                "FN" -> if (displayName.isBlank()) displayName = unescape(raw)
                "N" -> {
                    val parts = splitEscaped(raw, ';').map(::unescape)
                    name = PimStructuredName(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, parts.getOrElse(2) { "" }, parts.getOrElse(3) { "" }, parts.getOrElse(4) { "" })
                }
                "TEL" -> phones += PimLabeledValue(unescape(raw), normalizedType(params["TYPE"]), params["X-ABLABEL"].orEmpty(), params[ANDROID_TYPE]?.toIntOrNull())
                "EMAIL" -> emails += PimLabeledValue(unescape(raw), normalizedType(params["TYPE"]), params["X-ABLABEL"].orEmpty(), params[ANDROID_TYPE]?.toIntOrNull())
                "ADR" -> {
                    val p = splitEscaped(raw, ';').map(::unescape)
                    addresses += PimPostalAddress(
                        normalizedType(params["TYPE"]), params["X-ABLABEL"].orEmpty(),
                        p.getOrElse(0) { "" }, p.getOrElse(1) { "" }, p.getOrElse(2) { "" },
                        p.getOrElse(3) { "" }, p.getOrElse(4) { "" }, p.getOrElse(5) { "" }, p.getOrElse(6) { "" }
                    )
                }
                "ORG" -> {
                    val p = splitEscaped(raw, ';').map(::unescape)
                    organization = p.firstOrNull().orEmpty()
                    department = p.drop(1).filter(String::isNotBlank).joinToString(";")
                }
                "TITLE" -> jobTitle = unescape(raw)
                "BDAY" -> birthday = unescape(raw)
                "NOTE" -> notes += unescape(raw)
                "URL" -> websites += PimLabeledValue(unescape(raw), normalizedType(params["TYPE"]), params["X-ABLABEL"].orEmpty(), params[ANDROID_TYPE]?.toIntOrNull())
                "PHOTO" -> if (photo.isEmpty()) photo = photoData(raw, params["ENCODING"])
                NO_NAME -> unnamed = true
                EXTRA -> {
                    val p = splitEscaped(raw, ';').map(::unescape)
                    if (p.first() in EXTRA_TYPES) {
                        val columns = (1..EXTRA_COLUMNS).associateWith { p.getOrElse(it) { "" } }.filterValues(String::isNotEmpty)
                        if (columns.isNotEmpty()) extras += PimExtraRow(p.first(), columns)
                    }
                }
                "CATEGORIES" -> categories += splitEscaped(raw, ',').map(::unescape).filter(String::isNotBlank)
            }
        }
        return PimContactCard(
            displayName = if (unnamed) "" else displayName,
            phones = phones.map { it.value },
            emails = emails.map { it.value },
            name = if (unnamed) PimStructuredName() else name,
            typedPhones = phones,
            typedEmails = emails,
            addresses = addresses,
            organization = organization,
            department = department,
            jobTitle = jobTitle,
            birthday = birthday,
            notes = notes,
            websites = websites,
            categories = categories,
            photo = photo,
            extras = extras
        )
    }

    /** Photo en base64, sous la forme vCard 2.1, 3.0 ou 4.0 (« data: »). Une photo donnée par une adresse web est ignorée. */
    private fun photoData(raw: String, encoding: String?): String {
        val data = when {
            raw.startsWith("data:", ignoreCase = true) -> raw.substringAfter("base64,", "")
            encoding.equals("b", ignoreCase = true) || encoding.equals("BASE64", ignoreCase = true) -> raw
            else -> ""
        }
        return data.filterNot(Char::isWhitespace).takeIf { text -> text.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' } }.orEmpty()
    }

    private fun labeledLine(property: String, value: PimLabeledValue): String = buildString {
        append("$property;TYPE=${parameter(value.type)}")
        if (value.label.isNotBlank()) append(";X-ABLABEL=\"${quoteParameter(value.label)}\"")
        if (value.androidType != null) append(";$ANDROID_TYPE=${value.androidType}")
        append(":${escape(value.value)}\r\n")
    }

    private fun normalizedType(value: String?): String {
        val types = value?.lowercase()?.split(',')?.map { it.trim() }.orEmpty()
        return when {
            "cell" in types || "mobile" in types -> "mobile"
            "home" in types -> "home"
            "work" in types -> "work"
            "custom" in types || "x-custom" in types -> "custom"
            else -> "other"
        }
    }

    private fun parameter(value: String): String = value.uppercase().filter { it.isLetterOrDigit() || it == '-' }.ifBlank { "OTHER" }

    /** Escapes a parameter value that will be written between double quotes; line breaks become spaces. */
    private fun quoteParameter(value: String): String = value
        .replace("\r\n", " ")
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

    /** Reads a parameter value, removing optional double quotes and their backslash escapes. */
    private fun parameterValue(raw: String): String {
        val value = raw.trim()
        if (value.length < 2 || !value.startsWith('"') || !value.endsWith('"')) return value
        val inner = value.substring(1, value.length - 1)
        val result = StringBuilder(inner.length)
        var index = 0
        while (index < inner.length) {
            val character = inner[index++]
            if (character == '\\' && index < inner.length) result.append(inner[index++]) else result.append(character)
        }
        return result.toString()
    }

    private fun indexOfUnquoted(value: String, target: Char): Int {
        var quoted = false
        var escaped = false
        for ((index, char) in value.withIndex()) {
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                char == target && !quoted -> return index
            }
        }
        return -1
    }

    private fun splitUnquoted(value: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        var quoted = false
        var escaped = false
        for ((index, char) in value.withIndex()) {
            when {
                escaped -> escaped = false
                quoted && char == '\\' -> escaped = true
                char == '"' -> quoted = !quoted
                char == delimiter && !quoted -> {
                    result += value.substring(start, index)
                    start = index + 1
                }
            }
        }
        result += value.substring(start)
        return result
    }

    private fun splitEscaped(value: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        var escaped = false
        value.forEachIndexed { index, char ->
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == delimiter) {
                result += value.substring(start, index)
                start = index + 1
            }
        }
        result += value.substring(start)
        return result
    }

    private fun escape(value: String): String = value
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .replace("\\", "\\\\")
        .replace("\n", "\\n")
        .replace(",", "\\,")
        .replace(";", "\\;")

    private fun unescape(value: String): String {
        val result = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val character = value[index++]
            if (character == '\\' && index < value.length) {
                when (val escaped = value[index++]) {
                    'n', 'N' -> result.append('\n')
                    else -> result.append(escaped)
                }
            } else result.append(character)
        }
        return result.toString()
    }
}
