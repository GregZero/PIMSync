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
        val format = VCardCodec.format(payload)
        var card = VCardCodec.decode(payload)
        if (format >= VCardCodec.FORMAT) return card
        val ancestors = Ancestry.of(operation, history).filter { it.payload != null }
        fun complete(level: Int) = ancestors.firstOrNull { VCardCodec.format(it.payload.orEmpty()) >= level }?.let { VCardCodec.decode(it.payload.orEmpty()) }
        if (format < 2) {
            val before = complete(2)
            // Passée d'un ancien téléphone à l'autre, une adresse a pu tourner plusieurs fois.
            val several = before == null && ancestors.any { it.deviceId != operation.deviceId }
            card = card.copy(addresses = card.addresses.map { unshift(it, several) })
            if (before != null) card = completeOld(card, before)
        }
        return complete(3)?.let { completeNew(card, it) } ?: card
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

    /**
     * Une ancienne version ne sait ni garder ni supprimer ces champs : s'ils manquent, c'est elle qui les a perdus.
     * [level] : format que connaissait la version qui a écrit [card] ; seuls les champs plus récents sont repris de [before].
     */
    fun complete(card: PimContactCard, before: PimContactCard, level: Int): PimContactCard {
        val old = if (level < 2) completeOld(card, before) else card
        return if (level < 3) completeNew(old, before) else old
    }

    /** Champs arrivés avec le format 2 (0.3.58). */
    private fun completeOld(card: PimContactCard, before: PimContactCard): PimContactCard {
        val labels = before.addresses.associate { it.copy(label = "") to it.label }
        return card.copy(
            photo = card.photo.ifEmpty { before.photo },
            extras = card.extras + missingRows(card, before) { it in VCardCodec.FORMAT_2_TYPES },
            typedPhones = withTypes(card.typedPhones, before.typedPhones),
            typedEmails = withTypes(card.typedEmails, before.typedEmails),
            websites = withTypes(card.websites, before.websites),
            addresses = card.addresses.map { if (it.label.isBlank()) it.copy(label = labels[it].orEmpty()) else it }
        )
    }

    /** Champs arrivés avec le format 3. */
    private fun completeNew(card: PimContactCard, before: PimContactCard): PimContactCard = fillFlags(card, before).copy(
        name = if (card.displayName.isBlank()) card.name else card.name.copy(
            phoneticFamily = card.name.phoneticFamily.ifEmpty { before.name.phoneticFamily },
            phoneticGiven = card.name.phoneticGiven.ifEmpty { before.name.phoneticGiven },
            phoneticMiddle = card.name.phoneticMiddle.ifEmpty { before.name.phoneticMiddle }
        ),
        extras = card.extras + missingRows(card, before) { it !in VCardCodec.FORMAT_2_TYPES },
        // Ces précisions appartiennent à une société : elles ne suivent pas si elle a changé.
        organizationDetails = card.organizationDetails.ifEmpty { if (card.organization == before.organization) before.organizationDetails else emptyMap() }
    )

    private fun missingRows(card: PimContactCard, before: PimContactCard, wanted: (String) -> Boolean): List<PimExtraRow> {
        val present = card.extras.map { it.mimeType }.toSet()
        return before.extras.filter { wanted(it.mimeType) && it.mimeType !in present }
    }

    /** Favori, messagerie directe, numéro par défaut : là où [card] ne dit rien, ce que dit [other]. */
    fun fillFlags(card: PimContactCard, other: PimContactCard): PimContactCard {
        fun fill(values: List<PimLabeledValue>, from: List<PimLabeledValue>) = values.map { value ->
            val same = from.firstOrNull { it.value == value.value }
            value.copy(primary = value.primary ?: same?.primary, displayName = value.displayName.ifEmpty { same?.displayName.orEmpty() })
        }
        return card.copy(
            starred = card.starred ?: other.starred, sendToVoicemail = card.sendToVoicemail ?: other.sendToVoicemail,
            typedPhones = fill(card.typedPhones, other.typedPhones), typedEmails = fill(card.typedEmails, other.typedEmails)
        )
    }

    /**
     * La fiche lue sur le téléphone ne dit que ce qui est activé. « Plus favori » n'est écrit au journal que si [known],
     * la dernière version connue, en parlait : sinon ce téléphone effacerait les favoris que l'autre n'a pas encore envoyés.
     */
    fun withClearedFlags(local: PimContactCard, known: PimContactCard?): PimContactCard {
        if (known == null) return local
        fun clear(values: List<PimLabeledValue>, before: List<PimLabeledValue>) = values.map { value ->
            if (value.primary == null && before.any { it.value == value.value && it.primary != null }) value.copy(primary = 0) else value
        }
        return local.copy(
            starred = local.starred ?: known.starred?.let { false }, sendToVoicemail = local.sendToVoicemail ?: known.sendToVoicemail?.let { false },
            typedPhones = clear(local.typedPhones, known.typedPhones), typedEmails = clear(local.typedEmails, known.typedEmails)
        )
    }

    /** La fiche telle que le téléphone la rendrait : un réglage désactivé et un réglage jamais donné y sont pareils. */
    fun asShown(card: PimContactCard): PimContactCard {
        fun plain(values: List<PimLabeledValue>) = values.map { it.copy(primary = it.primary?.takeIf { p -> p > 0 }) }
        return card.copy(starred = card.starred?.takeIf { it }, sendToVoicemail = card.sendToVoicemail?.takeIf { it },
            typedPhones = plain(card.typedPhones), typedEmails = plain(card.typedEmails))
    }

    private fun withTypes(values: List<PimLabeledValue>, before: List<PimLabeledValue>): List<PimLabeledValue> = values.map { value ->
        if (value.androidType != null || value.type != "other") value
        else before.firstOrNull { it.value == value.value && it.type == value.type && it.androidType != null } ?: value
    }

    /**
     * Fiche de ce téléphone, enregistrée par une ancienne version ([level]) à partir de [operation] : des champs ont pu y
     * être oubliés et, avant la 0.3, les adresses écrites décalées. Seules les adresses qui sont exactement la forme décalée
     * du journal sont corrigées. [shared] : la même version, lue par [read].
     */
    fun repairLocal(local: PimContactCard, operation: Operation, shared: PimContactCard, level: Int = 1): PimContactCard {
        val completed = complete(local, shared, level)
        val payload = operation.payload ?: return completed
        if (level > 1 || !VCardCodec.isLegacy(payload)) return completed
        val shifted = VCardCodec.decode(payload).addresses.map { it.copy(label = "") }
        val correct = shared.addresses
        return completed.copy(addresses = completed.addresses.map { address ->
            val index = shifted.indexOf(address.copy(label = ""))
            if (index < 0) address else correct[index].copy(label = address.label.ifBlank { correct[index].label })
        })
    }

    /**
     * Vrai si la fiche du téléphone a des champs que le journal n'a pas, faute d'avoir su les écrire avant ([level]).
     * Favori et numéro par défaut ne comptent pas : deux téléphones mis à jour ensemble se contrediraient pour rien.
     */
    fun hasMore(local: PimContactCard, journal: PimContactCard, level: Int = 1): Boolean =
        !same(fillFlags(journal, local), fillFlags(complete(journal, local, level), local))

    /** Champs de [source] absents ou différents dans [copy], par leur nom affiché : avant de supprimer un original. */
    fun lost(source: PimContactCard, copy: PimContactCard): List<String> {
        val before = ContactCardFields.of(asShown(source)); val after = ContactCardFields.of(asShown(copy))
        // La photo est recompressée : seule sa présence se compare.
        return before.keys.filter { field ->
            if (field == ContactCardFields.PHOTO) source.photo.isNotEmpty() && copy.photo.isEmpty() else before[field] != after[field]
        }
    }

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
