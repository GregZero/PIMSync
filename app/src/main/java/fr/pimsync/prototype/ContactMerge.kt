package fr.pimsync.prototype

/** Compose une fiche à partir de plusieurs versions en conflit, champ par champ (mêmes noms que [ContactCardFields]). */
object ContactMerge {
    /** Choix « garder tout » d'un champ à plusieurs valeurs. */
    const val ALL = -1

    private class Field(val copy: (into: PimContactCard, from: PimContactCard) -> PimContactCard, val join: ((List<PimContactCard>) -> PimContactCard)? = null)

    private fun phones(card: PimContactCard) = card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } }
    private fun emails(card: PimContactCard) = card.typedEmails.ifEmpty { card.emails.map { PimLabeledValue(it) } }
    private fun digits(value: String) = value.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }.ifEmpty { value }

    private fun PimContactCard.withPhones(values: List<PimLabeledValue>) = copy(phones = values.map { it.value }, typedPhones = values)
    private fun PimContactCard.withEmails(values: List<PimLabeledValue>) = copy(emails = values.map { it.value }, typedEmails = values)

    private val fields = linkedMapOf(
        "Nom" to Field({ into, from -> into.copy(displayName = from.displayName, name = from.name) }),
        "Téléphones" to Field({ into, from -> into.withPhones(phones(from)) },
            { all -> all.first().withPhones(all.flatMap(::phones).distinctBy { digits(it.value) }) }),
        "E-mails" to Field({ into, from -> into.withEmails(emails(from)) },
            { all -> all.first().withEmails(all.flatMap(::emails).distinctBy { it.value.trim().lowercase() }) }),
        "Adresses" to Field({ into, from -> into.copy(addresses = from.addresses) },
            { all -> all.first().copy(addresses = all.flatMap { it.addresses }.distinctBy { it.formatted.lowercase() }) }),
        "Organisation" to Field({ into, from -> into.copy(organization = from.organization, organizationDetails = from.organizationDetails) }),
        "Service" to Field({ into, from -> into.copy(department = from.department) }),
        "Fonction" to Field({ into, from -> into.copy(jobTitle = from.jobTitle) }),
        "Anniversaire" to Field({ into, from -> into.copy(birthday = from.birthday) }),
        "Notes" to Field({ into, from -> into.copy(notes = from.notes) },
            { all -> all.first().copy(notes = all.flatMap { it.notes }.filter(String::isNotBlank).distinct()) }),
        "Sites web" to Field({ into, from -> into.copy(websites = from.websites) },
            { all -> all.first().copy(websites = all.flatMap { it.websites }.distinctBy { it.value.trim() }) }),
        "Catégories" to Field({ into, from -> into.copy(categories = from.categories) },
            { all -> all.first().copy(categories = all.flatMap { it.categories }.distinct()) }),
        "Favori" to Field({ into, from -> into.copy(starred = from.starred) }),
        "Messagerie directe" to Field({ into, from -> into.copy(sendToVoicemail = from.sendToVoicemail) }),
        ContactCardFields.PHOTO to Field({ into, from -> into.copy(photo = from.photo) }),
        ContactCardFields.EXTRAS to Field({ into, from -> into.copy(extras = from.extras) },
            { all -> all.first().copy(extras = all.flatMap { it.extras }.distinct()) })
    )

    /** Champs dont la valeur diffère entre les versions. */
    fun differing(versions: List<PimContactCard>): List<String> {
        val values = versions.map(ContactCardFields::of)
        return fields.keys.filter { field -> values.map { it[field].orEmpty() }.distinct().size > 1 }
    }

    fun canKeepAll(field: String): Boolean = fields[field]?.join != null

    /**
     * Choix proposé : la version qui a changé le champ depuis [base], quand une seule l'a fait. Sinon tout garder si
     * le champ le permet, ou la première version qui a une valeur.
     */
    fun suggest(field: String, versions: List<PimContactCard>, base: PimContactCard?): Int {
        val values = versions.map { ContactCardFields.of(it)[field].orEmpty() }
        if (base != null) {
            val before = ContactCardFields.of(base)[field].orEmpty()
            val changed = values.indices.filter { values[it] != before }
            if (changed.map { values[it] }.distinct().size == 1) return changed.first()
        }
        if (canKeepAll(field)) return ALL
        return values.indexOfFirst(String::isNotBlank).coerceAtLeast(0)
    }

    /** [choices] : champ → numéro de la version à reprendre, ou [ALL]. Les autres champs sont identiques partout. */
    fun build(versions: List<PimContactCard>, choices: Map<String, Int>): PimContactCard =
        choices.entries.fold(versions.first()) { card, (name, choice) ->
            val field = fields.getValue(name)
            if (choice == ALL) field.copy(card, checkNotNull(field.join) { "« $name » n'a qu'une valeur" }(versions))
            else field.copy(card, versions[choice])
        }
}
