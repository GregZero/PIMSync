package fr.pimsync.prototype

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * Lit un fichier .vcf reçu d'une autre application (partage depuis Contacts, export…) :
 * sépare les fiches, puis ramène les particularités du vCard 2.1 (QUOTED-PRINTABLE,
 * CHARSET, types sans « TYPE= ») à la forme vCard 3.0 que comprend [VCardCodec].
 */
object VCardFileImport {
    fun parse(text: String): List<PimContactCard> =
        split(text).map { VCardCodec.decode(normalize(it)) }
            .filter { it.displayName.isNotBlank() || it.phones.isNotEmpty() || it.emails.isNotEmpty() || it.name != PimStructuredName() }
            .map { card -> if (card.displayName.isNotBlank()) card else card.copy(displayName = fallbackName(card)) }

    /** Découpe un fichier en fiches BEGIN:VCARD … END:VCARD. */
    fun split(text: String): List<String> {
        val cards = mutableListOf<String>()
        var current: StringBuilder? = null
        text.replace("\r\n", "\n").replace('\r', '\n').lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.equals("BEGIN:VCARD", ignoreCase = true) -> current = StringBuilder().append(line).append('\n')
                trimmed.equals("END:VCARD", ignoreCase = true) -> current?.let {
                    it.append(line).append('\n')
                    cards += it.toString()
                    current = null
                }
                else -> current?.append(line)?.append('\n')
            }
        }
        return cards
    }

    /** Convertit une fiche vCard 2.1 ou 3.0 en lignes que [VCardCodec.decode] sait lire. */
    fun normalize(card: String): String {
        val lines = card.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val joined = mutableListOf<String>()
        var index = 0
        while (index < lines.size) {
            var line = lines[index++]
            // QUOTED-PRINTABLE : un « = » final annonce la suite de la valeur sur la ligne suivante.
            if (isQuotedPrintable(line)) {
                while (line.endsWith("=") && index < lines.size) line = line.dropLast(1) + lines[index++]
            }
            joined += line
        }
        return joined.joinToString("\r\n") { line -> normalizeLine(line) }
    }

    private fun isQuotedPrintable(line: String): Boolean {
        val head = line.substringBefore(':')
        return head.contains("QUOTED-PRINTABLE", ignoreCase = true)
    }

    private fun normalizeLine(line: String): String {
        val separator = line.indexOf(':')
        // Les paramètres entre guillemets (libellés) sont déjà au format 3.0 : on n'y touche pas.
        if (separator < 1 || line.startsWith(" ") || line.startsWith("\t") || '"' in line.substring(0, separator)) return line
        val headParts = line.substring(0, separator).split(';')
        var value = line.substring(separator + 1)
        var charset = Charsets.UTF_8
        var quotedPrintable = false
        val kept = mutableListOf(headParts.first())
        for (parameter in headParts.drop(1)) {
            val equals = parameter.indexOf('=')
            val key = if (equals > 0) parameter.substring(0, equals).trim().uppercase() else ""
            val parameterValue = if (equals > 0) parameter.substring(equals + 1).trim() else parameter.trim()
            when {
                key == "ENCODING" && parameterValue.equals("QUOTED-PRINTABLE", ignoreCase = true) -> quotedPrintable = true
                key == "" && parameterValue.equals("QUOTED-PRINTABLE", ignoreCase = true) -> quotedPrintable = true
                key == "CHARSET" -> charset = runCatching { Charset.forName(parameterValue.trim('"')) }.getOrDefault(Charsets.UTF_8)
                key == "" && parameterValue.isNotEmpty() -> kept += "TYPE=$parameterValue"
                else -> kept += parameter
            }
        }
        if (quotedPrintable) value = decodeQuotedPrintable(value, charset)
        return kept.joinToString(";") + ":" + value
    }

    private fun decodeQuotedPrintable(value: String, charset: Charset): String {
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            val character = value[index]
            val hex = if (character == '=' && index + 2 < value.length) value.substring(index + 1, index + 3).toIntOrNull(16) else null
            if (hex != null) {
                bytes.write(hex)
                index += 3
            } else {
                value.substring(index, index + 1).toByteArray(charset).forEach { bytes.write(it.toInt()) }
                index++
            }
        }
        return String(bytes.toByteArray(), charset)
    }

    private fun fallbackName(card: PimContactCard): String =
        listOf(card.name.prefix, card.name.given, card.name.additional, card.name.family, card.name.suffix)
            .filter(String::isNotBlank).joinToString(" ")
            .ifBlank { card.organization }
            .ifBlank { card.phones.firstOrNull().orEmpty() }
            .ifBlank { card.emails.firstOrNull().orEmpty() }
}
