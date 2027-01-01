package fr.pimsync.prototype

import fr.pimsync.engine.Operation

/** Ce que les proches partagent, lu dans Commun. [own] : identité de l'utilisateur, dont les propres objets sont laissés de côté. */
class SharedInbox(private val journal: SharedJournal, private val own: SharedIdentity?) {
    private val mine: Set<String> = own?.let { identity -> (identity.retired.map { SharedKeys.ownerId(it.publicKey) } + identity.owner).toSet() }.orEmpty()

    val members: Map<String, SharedMember> by lazy {
        journal.ids(SharedIds.MEMBER).map(SharedIds::ownerOf).filter { it !in mine }.mapNotNull { owner ->
            SharedHeads.shown(journal.history(SharedIds.member(owner)))?.payload?.let { runCatching { SharedMember.decode(owner, it) }.getOrNull() }
        }.associateBy { it.owner }
    }

    val calendars: Map<String, SharedCalendar> by lazy {
        others(SharedIds.CALENDAR).mapNotNull { (id, operation) -> runCatching { SharedCalendar.decode(id, operation.payload!!) }.getOrNull() }.associateBy { it.id }
    }

    /** Événements des agendas encore partagés. */
    fun events(): Map<String, Operation> = others(SharedIds.EVENT).filterKeys { SharedIds.calendarOf(it) in calendars }

    fun contacts(): Map<String, Operation> = others(SharedIds.CONTACT)

    /** Les objets d'une personne qui a retiré sa fiche ne s'affichent plus. */
    private fun others(prefix: String): Map<String, Operation> = journal.ids(prefix).filter { SharedIds.ownerOf(it) in members }.sorted()
        .mapNotNull { id -> SharedHeads.shown(journal.history(id))?.let { id to it } }.toMap()
}

/** Un même contact chez plusieurs personnes : une seule fiche s'affiche, sans fusion. */
object SharedDuplicates {
    class Keys(val name: String, val emails: Set<String>, val numbers: Set<String>, val mobiles: Set<String>)

    fun keys(card: PimContactCard): Keys {
        val phones = card.typedPhones.ifEmpty { card.phones.map { PimLabeledValue(it) } }.map { number(it.value) to it }.filter { it.first.isNotEmpty() }
        return Keys(
            name = card.displayName.trim().lowercase(),
            emails = card.typedEmails.map { it.value }.ifEmpty { card.emails }.map { it.trim().lowercase() }.filter(String::isNotEmpty).toSet(),
            numbers = phones.map { it.first }.toSet(),
            mobiles = phones.filter { (number, phone) -> phone.type == "mobile" || isFrenchMobile(number) }.map { it.first }.toSet()
        )
    }

    /** « 06 12… », « +33 6 12… » et « 0033 6 12… » sont le même numéro : on compare les neuf derniers chiffres. */
    private fun number(value: String): String = value.filter(Char::isDigit).let { if (it.length >= 9) it.takeLast(9) else it }

    private fun isFrenchMobile(number: String) = number.length == 9 && (number[0] == '6' || number[0] == '7')

    /** Un numéro fixe est souvent celui de toute une famille : il ne suffit pas, il faut aussi le même nom. */
    fun same(a: Keys, b: Keys): Boolean = a.emails.any { it in b.emails } ||
        a.numbers.any { it in b.numbers && (it in a.mobiles || it in b.mobiles || (a.name.isNotEmpty() && a.name == b.name)) }

    /** Sépare les fiches reçues à afficher de celles que l'utilisateur a déjà, chez lui ([own]) ou par une autre personne. */
    fun <T> split(own: List<Keys>, received: List<Pair<T, Keys>>): Pair<List<T>, List<T>> {
        val index = HashMap<String, MutableList<Keys>>()
        fun add(keys: Keys) = (keys.emails + keys.numbers).forEach { index.getOrPut(it) { mutableListOf() } += keys }
        own.forEach(::add)
        val (shown, hidden) = received.partition { (_, keys) ->
            val unique = (keys.emails + keys.numbers).none { key -> index[key].orEmpty().any { same(it, keys) } }
            if (unique) add(keys)
            unique
        }
        return shown.map { it.first } to hidden.map { it.first }
    }
}
