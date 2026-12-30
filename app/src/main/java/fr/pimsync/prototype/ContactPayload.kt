package fr.pimsync.prototype

import fr.pimsync.engine.Ancestry
import fr.pimsync.engine.Operation

/**
 * Lit une fiche du journal en réparant ce qu'une version antérieure à la 0.3 y a mal écrit ou oublié :
 * adresses décalées, photo et champs supplémentaires absents. Le résultat ne dépend que du journal, donc tous les
 * téléphones à jour obtiennent la même fiche. Rien n'est réécrit dans le journal.
 */
object ContactPayload {
    fun read(operation: Operation, history: List<Operation>): PimContactCard {
        val payload = operation.payload.orEmpty()
        val card = VCardCodec.decode(payload)
        if (!VCardCodec.isLegacy(payload)) return card
        val ancestors = Ancestry.of(operation, history).filter { it.payload != null }
        val complete = ancestors.firstOrNull { !VCardCodec.isLegacy(it.payload.orEmpty()) }
        // Passée d'un ancien téléphone à l'autre, une adresse a pu tourner plusieurs fois.
        val several = complete == null && ancestors.any { it.deviceId != operation.deviceId }
        val repaired = card.copy(addresses = card.addresses.map { unshift(it, several) })
        return if (complete == null) repaired else completeFrom(repaired, VCardCodec.decode(complete.payload.orEmpty()))
    }

    /** Fiches des autres comptes contenues dans une archive : celles d'avant la 0.3 ont aussi des adresses décalées. */
    fun fromArchive(text: String): List<PimContactCard> = VCardFileImport.split(text).flatMap { raw ->
        val cards = VCardFileImport.parse(raw)
        if (VCardCodec.isLegacy(raw)) cards.map { card -> card.copy(addresses = card.addresses.map { unshift(it, several = false) }) } else cards
    }

    /** Une ancienne version lisait la rue comme boîte postale, la boîte postale comme quartier et le quartier comme rue. */
    private fun unshift(address: PimPostalAddress, several: Boolean): PimPostalAddress {
        fun once(a: PimPostalAddress) = a.copy(street = a.poBox, poBox = a.extended, extended = a.street)
        var result = once(address)
        if (several) repeat(2) {
            if (result.street.isBlank() && (result.poBox.isNotBlank() || result.extended.isNotBlank())) result = once(result)
        }
        return result
    }

    /** Une ancienne version ne sait ni garder ni supprimer ces champs : s'ils manquent, c'est elle qui les a perdus. */
    private fun completeFrom(card: PimContactCard, before: PimContactCard): PimContactCard {
        val labels = before.addresses.associate { it.copy(label = "") to it.label }
        return card.copy(
            photo = card.photo.ifEmpty { before.photo },
            extras = card.extras.ifEmpty { before.extras },
            typedPhones = withTypes(card.typedPhones, before.typedPhones),
            typedEmails = withTypes(card.typedEmails, before.typedEmails),
            websites = withTypes(card.websites, before.websites),
            addresses = card.addresses.map { if (it.label.isBlank()) it.copy(label = labels[it].orEmpty()) else it }
        )
    }

    private fun withTypes(values: List<PimLabeledValue>, before: List<PimLabeledValue>): List<PimLabeledValue> = values.map { value ->
        if (value.androidType != null || value.type != "other") value
        else before.firstOrNull { it.value == value.value && it.type == value.type && it.androidType != null } ?: value
    }

    /**
     * Fiche de ce téléphone, enregistrée par une ancienne version à partir de [operation] : ses adresses ont pu y être
     * écrites décalées, et la photo ou d'autres champs oubliés. Seules les adresses qui sont exactement la forme décalée
     * du journal sont corrigées. [shared] : la même version, lue par [read].
     */
    fun repairLocal(local: PimContactCard, operation: Operation, shared: PimContactCard): PimContactCard {
        val completed = completeFrom(local, shared)
        val payload = operation.payload ?: return completed
        if (!VCardCodec.isLegacy(payload)) return completed
        val shifted = VCardCodec.decode(payload).addresses.map { it.copy(label = "") }
        val correct = shared.addresses
        return completed.copy(addresses = completed.addresses.map { address ->
            val index = shifted.indexOf(address.copy(label = ""))
            if (index < 0) address else correct[index].copy(label = address.label.ifBlank { correct[index].label })
        })
    }

    /** Vrai si la fiche du téléphone a une photo ou des champs que le journal n'a pas, faute d'avoir su les écrire avant. */
    fun hasMore(local: PimContactCard, journal: PimContactCard): Boolean =
        (local.photo.isNotEmpty() && journal.photo.isEmpty()) ||
            (local.extras.isNotEmpty() && journal.extras.isEmpty()) ||
            typed(local).any { it !in typed(journal) }

    /** La fiche du journal, plus ce que seul le téléphone possède : une mise à jour reçue ne l'efface pas. */
    fun keepLocalExtras(journal: PimContactCard, local: PimContactCard): PimContactCard = completeFrom(journal, local)

    private fun typed(card: PimContactCard) =
        (card.typedPhones + card.typedEmails + card.websites).filter { it.androidType != null }.map { it.value to it.androidType }.toSet()

    /** Même contenu, à l'ordre et à la présentation près. */
    fun same(a: PimContactCard, b: PimContactCard): Boolean = canonical(a) == canonical(b)

    private fun canonical(card: PimContactCard): PimContactCard {
        fun sorted(values: List<PimLabeledValue>) = values.filter { it.value.isNotBlank() }.sortedBy { "${it.value}|${it.type}|${it.label}|${it.androidType}" }
        val phones = sorted(card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } })
        val emails = sorted(card.typedEmails.ifEmpty { card.emails.map { PimLabeledValue(it) } })
        return card.copy(
            phones = phones.map { it.value }, emails = emails.map { it.value }, typedPhones = phones, typedEmails = emails,
            addresses = card.addresses.sortedBy { it.toString() },
            notes = listOf(card.notes.filter(String::isNotBlank).joinToString("\n")).filter(String::isNotBlank),
            websites = sorted(card.websites),
            categories = card.categories.filter(String::isNotBlank).distinct().sorted(),
            extras = card.extras.sortedBy { it.toString() }
        )
    }
}
