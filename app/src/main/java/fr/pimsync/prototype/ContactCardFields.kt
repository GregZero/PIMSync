package fr.pimsync.prototype

/** Flattens a contact card into named text fields so competing versions can be compared. */
object ContactCardFields {
    fun of(card: PimContactCard): Map<String, String> = linkedMapOf(
        "Nom" to card.displayName + listOf(card.name.phoneticGiven, card.name.phoneticMiddle, card.name.phoneticFamily)
            .filter(String::isNotBlank).joinToString(" ").let { if (it.isEmpty()) "" else " (se prononce $it)" },
        "Téléphones" to labeled(card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } }),
        "E-mails" to labeled(card.typedEmails.ifEmpty { card.emails.map { PimLabeledValue(it) } }),
        "Adresses" to card.addresses.filter { it.formatted.isNotBlank() }
            .map { withType(it.formatted, it.type) }.sorted().joinToString(" ; "),
        "Organisation" to (listOf(card.organization) + card.organizationDetails.toSortedMap().filterKeys { it != 2 }.values)
            .filter(String::isNotBlank).joinToString(", "),
        "Service" to card.department,
        "Fonction" to card.jobTitle,
        "Anniversaire" to card.birthday,
        "Notes" to card.notes.filter(String::isNotBlank).joinToString(" / "),
        "Sites web" to card.websites.map { it.value }.filter(String::isNotBlank).sorted().joinToString(" ; "),
        "Catégories" to card.categories.filter(String::isNotBlank).distinct().sorted().joinToString(", "),
        "Favori" to if (card.starred == true) "oui" else "",
        "Messagerie directe" to if (card.sendToVoicemail == true) "oui" else "",
        PHOTO to if (card.photo.isEmpty()) "" else "photo ${Integer.toHexString(card.photo.hashCode())}",
        EXTRAS to card.extras.map(::extra).sorted().joinToString(" ; ")
    )

    const val PHOTO = "Photo"
    const val EXTRAS = "Autres informations"

    /** « Surnom : Gégé », « Relation : Marie »… */
    private fun extra(row: PimExtraRow): String {
        val name = typeName(row.mimeType)
        val shown = if (row.mimeType in VCardCodec.FORMAT_2_TYPES) listOf(1, 4, 3) else (1..VCardCodec.EXTRA_COLUMNS).toList()
        // Deux images différentes doivent se distinguer à l'écran, même sans aperçu.
        val content = if (row.blob.isEmpty()) null else "image ou donnée ${Integer.toHexString(row.blob.hashCode())}"
        return "$name : " + (shown.mapNotNull { row.columns[it]?.takeIf(String::isNotBlank) } + listOfNotNull(content)).joinToString(", ")
    }

    /** Nom français d'un type de donnée d'Android. */
    fun typeName(mimeType: String): String = when (mimeType.substringAfter('/')) {
        "nickname" -> "Surnom"
        "im" -> "Messagerie"
        "relation" -> "Relation"
        "contact_event" -> "Date"
        "sip_address" -> "SIP"
        "organization" -> "Organisation"
        "calling_card" -> "Fiche d’appel"
        "identity" -> "Identité"
        "photo" -> "Photo"
        "name" -> "Nom"
        "phone_v2" -> "Téléphone"
        "email_v2" -> "E-mail"
        "postal-address_v2" -> "Adresse"
        "note" -> "Note"
        "website" -> "Site web"
        "group_membership" -> "Groupe"
        else -> "Autre donnée (${mimeType.substringAfterLast('/').removePrefix("vnd.")})"
    }

    private fun labeled(values: List<PimLabeledValue>): String =
        values.filter { it.value.isNotBlank() }.map { withType(it.value, it.type) + (if ((it.primary ?: 0) > 0) " [par défaut]" else "") }.sorted().joinToString(" ; ")

    private fun withType(value: String, type: String): String =
        when (type) {
            "", "other" -> value
            "home" -> "$value (domicile)"
            "work" -> "$value (travail)"
            "custom" -> "$value (personnalisé)"
            else -> "$value ($type)"
        }
}
