package fr.pimsync.prototype

import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.Operation
import fr.pimsync.engine.OperationReadResult
import fr.pimsync.engine.OperationStore
import fr.pimsync.engine.PimSyncEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Alice (deux téléphones) et Bob (un téléphone) autour d'un dossier Commun ; chaque téléphone a sa copie des dossiers. */
class SharingTest {
    private class Folder : OperationStore {
        val files = linkedMapOf<String, Operation>()
        override fun readAll() = OperationReadResult(files.values.toList())
        override fun append(operation: Operation) {
            // Aller et retour par le format des fichiers, comme sur un téléphone.
            files[operation.operationId] = OperationJson.decode(JSONObject(OperationJson.encode(operation).toString()))
        }
        fun copyTo(other: Folder) = files.forEach { (id, operation) -> other.files.putIfAbsent(id, operation) }
    }

    private class Phone(val id: String) {
        val personal = Folder()
        val common = Folder()
        val engine = PimSyncEngine(personal, id)
        fun identity() = SharedIdentity.read(engine)
        fun journal() = SharedJournal(common)
        fun inbox() = SharedInbox(journal(), identity())
        fun publish(force: Boolean = false): SharedPublisher {
            val journal = journal()
            return SharedPublisher(engine, journal, PimSyncEngine(journal, "c-$id"), identity()!!, force).apply { contacts(); calendars() }
        }
        fun card(name: String, phone: String = "0612345678", note: String = "secret") = PimContactCard(name, listOf(phone), emptyList(),
            typedPhones = listOf(PimLabeledValue(phone, "mobile", primary = 2)), notes = listOf(note), categories = listOf("Clients"), starred = true)
        fun save(id: String, card: PimContactCard) = engine.upsert(CONTACT + id, VCardCodec.encode(card))
        fun share(id: String, on: Boolean = true) = engine.upsert(ShareMark.id(CONTACT + id), ShareMark(on).encode())
        fun contact(id: String) = (engine.inspect(CONTACT + id).state as? ObjectState.Current)?.let { VCardCodec.decode(it.operation.payload!!) }
        fun received() = inbox().contacts().mapValues { VCardCodec.decode(it.value.payload!!) }
        /** Bob change le numéro d'une fiche reçue. */
        fun edit(keys: SharedKeys.Pair, phone: String, delete: Boolean = false) {
            val journal = journal()
            val (id, shown) = SharedInbox(journal, null).contacts().entries.first()
            val engine = PimSyncEngine(journal, "c-${this.id}")
            val card = VCardCodec.decode(shown.payload!!)
            journal.signing(keys) {
                if (delete) engine.deleteFromBase(id, shown.version)
                else engine.upsertFromBase(id, VCardCodec.encode(card.copy(phones = listOf(phone), typedPhones = listOf(PimLabeledValue(phone, "mobile")))), shown.version)
            }
        }
    }

    private val a1 = Phone("tel-a1")
    private val a2 = Phone("tel-a2")
    private val bob = Phone("tel-b")
    private val aliceKeys = SharedKeys.generate()

    private fun spreadPersonal() { a1.personal.copyTo(a2.personal); a2.personal.copyTo(a1.personal) }
    private fun spreadCommon() { repeat(2) { listOf(a1, a2, bob).let { all -> all.forEach { x -> all.forEach { y -> if (x !== y) x.common.copyTo(y.common) } } } } }
    private fun round() { spreadPersonal(); spreadCommon(); a1.publish(); a2.publish(); spreadPersonal(); spreadCommon() }
    private fun settle() { repeat(3) { round() } }
    private fun identity(lock: EditLock? = null, notes: Boolean = false) =
        a1.engine.upsert(SharedIds.IDENTITY, SharedIdentity(aliceKeys, "Alice", lock, notes).encode())
    private fun quiet() { val before = a1.common.files.size + a1.personal.files.size; settle(); assertEquals(before, a1.common.files.size + a1.personal.files.size) }

    @Test
    fun `only ticked contacts reach the others, without the note, and leave when unticked`() {
        identity()
        a1.save("1", a1.card("Paul")); a1.save("2", a1.card("Privé", "0699999999")); a1.share("1")
        settle()
        val received = bob.received().values.single()
        assertEquals("Paul", received.displayName)
        assertTrue(received.notes.isEmpty() && received.categories.isEmpty() && received.starred == null)
        assertFalse(bob.common.files.values.any { "Privé" in it.payload.orEmpty() || "secret" in it.payload.orEmpty() || "Clients" in it.payload.orEmpty() })
        assertTrue(a1.inbox().contacts().isEmpty())
        quiet()
        a2.save("1", a2.card("Paul B")); settle()
        assertEquals("Paul B", bob.received().values.single().displayName)
        a1.share("1", false); settle()
        assertTrue(bob.received().isEmpty())
        a2.share("1"); settle()
        assertEquals(1, bob.received().size)
        quiet()
    }

    @Test
    fun `without the password a change is ignored`() {
        identity(SharedKeys.lock("mot de passe"))
        a1.save("1", a1.card("Paul")); a1.share("1"); settle()
        bob.edit(SharedKeys.generate(), "0700000000"); settle()
        assertEquals("0612345678", bob.received().values.single().phones.single())
        assertEquals("0612345678", a1.contact("1")!!.phones.single())
        // Copier la signature d'une autre opération ne sert à rien non plus.
        val genuine = bob.common.files.values.first { it.objectId.startsWith(SharedIds.CONTACT) }
        assertFalse(SharedKeys.verify(genuine.copy(payload = genuine.payload + " ")))
        assertFalse(SharedKeys.verify(genuine.copy(version = genuine.version.increment(genuine.deviceId))))
        assertFalse(SharedKeys.verify(genuine.copy(proof = genuine.proof!!.copy(sources = emptyList()))))
    }

    @Test
    fun `with the password a change comes back and private fields stay`() {
        val lock = SharedKeys.lock("mot de passe")
        identity(lock); a1.save("1", a1.card("Paul")); a1.share("1"); settle()
        assertNull(SharedKeys.unlock(lock, "autre chose"))
        val key = SharedKeys.unlock(SharedMember.decode("x", bob.common.files.values.first { it.objectId.startsWith(SharedIds.MEMBER) }.payload!!).lock!!, "mot de passe")!!
        bob.edit(key, "0711111111"); settle()
        for (phone in listOf(a1, a2)) {
            val card = phone.contact("1")!!
            assertEquals("0711111111", card.phones.single())
            assertEquals(listOf("secret"), card.notes)
            assertEquals(listOf("Clients"), card.categories)
            assertEquals(true, card.starred)
        }
        quiet()
        // Une note changée chez Alice ne regarde pas Bob : sa modification suivante ne crée pas de conflit.
        a1.engine.upsert(CONTACT + "1", VCardCodec.encode(a1.contact("1")!!.copy(notes = listOf("autre")))); settle()
        bob.edit(key, "0722222222"); settle()
        assertEquals("0722222222", a2.contact("1")!!.phones.single())
        assertEquals(listOf("autre"), a2.contact("1")!!.notes)
        // Un proche ne peut pas retirer un contact du partage.
        bob.edit(key, "", delete = true); settle()
        assertNotNull(a1.contact("1")); assertEquals(1, bob.received().size)
    }

    @Test
    fun `changes made on both sides become a conflict to settle, nothing is lost`() {
        val lock = SharedKeys.lock("mot de passe"); val key = SharedKeys.unlock(lock, "mot de passe")!!
        identity(lock); a1.save("1", a1.card("Paul")); a1.share("1"); settle()
        a1.save("1", a1.card("Paul", "0733333333")); bob.edit(key, "0744444444"); settle()
        val conflict = a2.engine.inspect(CONTACT + "1").state as ObjectState.Conflict
        assertEquals(setOf("0733333333", "0744444444"), conflict.concurrentOperations.map { VCardCodec.decode(it.payload!!).phones.single() }.toSet())
        assertEquals(1, bob.received().size)
        quiet()
        // Bob modifie encore pendant le conflit : la version d'Alice reste.
        bob.edit(key, "0755555555"); settle()
        val still = a1.engine.inspect(CONTACT + "1").state as ObjectState.Conflict
        assertTrue(still.concurrentOperations.any { VCardCodec.decode(it.payload!!).phones.single() == "0733333333" })
        a2.save("1", a2.card("Paul", "0766666666")); settle()
        assertEquals("0766666666", bob.received().values.single().phones.single())
        assertEquals("0766666666", a1.contact("1")!!.phones.single())
        quiet()
    }

    @Test
    fun `a device that is late does not bring an old version back`() {
        identity(); a1.save("1", a1.card("Paul")); a1.share("1"); settle()
        a1.save("1", a1.card("Paul", "0777777777")); a1.publish(); spreadCommon()
        val late = a2.publish()
        assertTrue(late.waiting > 0)
        spreadCommon()
        assertEquals("0777777777", bob.received().values.single().phones.single())
        settle(); assertEquals(0, a2.publish().waiting)
    }

    @Test
    fun `changing the password stops the former one and keeps earlier changes`() {
        val old = SharedKeys.lock("ancien mdp"); val key = SharedKeys.unlock(old, "ancien mdp")!!
        identity(old); a1.save("1", a1.card("Paul")); a1.share("1"); settle()
        bob.edit(key, "0788888888"); spreadCommon()
        identity(SharedKeys.lock("nouveau mdp")); settle()
        assertEquals("0788888888", a2.contact("1")!!.phones.single())
        assertEquals("0788888888", bob.received().values.single().phones.single())
        bob.edit(key, "0799999999"); settle()
        assertEquals("0788888888", a1.contact("1")!!.phones.single())
    }

    @Test
    fun `two devices that each created an identity end up with one`() {
        a1.engine.upsert(SharedIds.IDENTITY, SharedIdentity(aliceKeys, "Alice").encode()); a1.save("1", a1.card("Paul")); a1.share("1")
        a2.engine.upsert(SharedIds.IDENTITY, SharedIdentity(SharedKeys.generate(), "Alice").encode()); a2.save("2", a2.card("Luc", "0711112222")); a2.share("2")
        a1.publish(); a2.publish(); spreadCommon(); assertEquals(2, bob.inbox().members.size)
        settle()
        assertEquals(a1.identity(), a2.identity())
        assertEquals(1, bob.inbox().members.size)
        assertEquals(setOf("Paul", "Luc"), bob.received().values.map { it.displayName }.toSet())
        assertTrue(a1.inbox().contacts().isEmpty())
        quiet()
    }

    @Test
    fun `a restored Personal folder can publish again when asked`() {
        identity(); a1.save("1", a1.card("Paul")); a1.share("1"); settle()
        a1.personal.files.clear(); a2.personal.files.clear()
        identity(); a1.save("1", a1.card("Paul", "0710101010")); a1.share("1")
        assertTrue(a1.publish().waiting > 0)
        assertEquals(0, a1.publish(force = true).waiting); spreadCommon()
        assertEquals("0710101010", bob.received().values.single().phones.single())
    }

    @Test
    fun `restoring a backup never shares again what was unticked since`() {
        identity(); a1.save("1", a1.card("Paul")); a1.share("1")
        val backup = a1.engine.inspectAll()
        a1.share("1", false); identity(SharedKeys.lock("mot de passe"))
        for (all in listOf(false, true)) assertTrue(BackupRestore.plan(a1.engine.inspectAll(), backup, all) { emptyList() }.writes.isEmpty())
        BackupRestore.apply(bob.engine, BackupRestore.plan(emptyList(), backup, false) { emptyList() })
        assertEquals(aliceKeys, bob.identity()!!.keys)
        assertTrue(ShareMark.of(bob.engine.inspect(ShareMark.id(CONTACT + "1"))).shared)
    }

    // --- Agendas ---

    private fun event(title: String) = PimEventSeries(PimEvent(uid = "u-$title", title = title, startMillis = 1_800_000_000_000L, endMillis = 1_800_003_600_000L, timeZone = "Europe/Paris"))
    private fun Phone.event(id: String, calendar: String, title: String) = engine.upsert(PimSyncCalendar.EVENT_PREFIX + id, EventPayload.wrap(calendar, event(title), null))
    private fun Phone.titles() = inbox().events().values.map { ICalendarCodec.decodeOne(it.payload!!).master.title }.toSet()
    private val family = CalendarDefs.PREFIX + "famille"

    private fun shareCalendar(lock: EditLock?) {
        identity()
        a1.engine.upsert(family, CalendarDefs.encode(CalendarDef(family, "Famille", 1)))
        a1.event("e1", family, "Repas"); a1.event("e2", CalendarDefs.DEFAULT_ID, "Médecin")
        a1.engine.upsert(ShareMark.id(family), ShareMark(true, lock).encode()); settle()
    }

    @Test
    fun `a shared calendar shows its events only, and follows moves and removals`() {
        shareCalendar(null)
        assertEquals("Famille", bob.inbox().calendars.values.single().name)
        assertEquals(setOf("Repas"), bob.titles())
        assertFalse(bob.common.files.values.any { "Médecin" in it.payload.orEmpty() })
        quiet()
        a2.event("e2", family, "Médecin"); a1.engine.delete(PimSyncCalendar.EVENT_PREFIX + "e1"); settle()
        assertEquals(setOf("Médecin"), bob.titles())
        a1.event("e2", CalendarDefs.DEFAULT_ID, "Médecin"); settle()
        assertTrue(bob.titles().isEmpty())
        a1.event("e3", family, "Cinéma"); settle()
        // Rendu privé : on ne partage plus rien, plutôt que de publier en clair.
        a1.engine.upsert(family, CalendarDefs.encode(CalendarProtection.withPassword(CalendarDef(family, "Famille", 1), "x").first)); settle()
        assertTrue(bob.titles().isEmpty() && bob.inbox().calendars.isEmpty())
    }

    @Test
    fun `with the calendar password a relative adds, changes and removes events`() {
        val lock = SharedKeys.lock("famille12"); val key = SharedKeys.unlock(lock, "famille12")!!
        shareCalendar(lock)
        fun write(keys: SharedKeys.Pair, action: (PimSyncEngine, String) -> Unit) {
            val journal = bob.journal()
            journal.signing(keys) { action(PimSyncEngine(journal, "c-bob"), SharedInbox(journal, null).calendars.keys.single()) }
        }
        write(key) { engine, calendar -> engine.upsert(SharedIds.newEvent(calendar), ICalendarCodec.encode(event("Anniversaire"))) }
        write(SharedKeys.generate()) { engine, calendar -> engine.upsert(SharedIds.newEvent(calendar), ICalendarCodec.encode(event("Intrus"))) }
        settle()
        fun mine(phone: Phone) = phone.engine.inspectAll().filter { it.objectId.startsWith(PimSyncCalendar.EVENT_PREFIX) }.mapNotNull { (it.state as? ObjectState.Current)?.operation?.payload }
            .filter { EventPayload.calendarOf(it) == family }.map { ICalendarCodec.decodeOne(it).master.title }.toSet()
        assertEquals(setOf("Repas", "Anniversaire"), mine(a1)); assertEquals(mine(a1), mine(a2)); assertEquals(mine(a1), bob.titles())
        quiet()
        val meal = bob.inbox().events().entries.first { "Repas" in it.value.payload!! }
        write(key) { engine, _ -> engine.deleteFromBase(meal.key, meal.value.version) }; settle()
        assertEquals(setOf("Anniversaire"), mine(a2)); assertEquals(setOf("Anniversaire"), bob.titles())
        quiet()
    }

    // --- Doublons ---

    private fun keys(name: String, phone: String, type: String = "mobile", mail: String = "") = SharedDuplicates.keys(PimContactCard(name, listOf(phone),
        listOf(mail).filter(String::isNotEmpty), typedPhones = listOf(PimLabeledValue(phone, type)), typedEmails = listOf(mail).filter(String::isNotEmpty).map { PimLabeledValue(it) }))

    @Test
    fun `a contact I already have is not shown twice, a shared landline does not hide anyone`() {
        val own = listOf(keys("Papa", "06 12 34 56 78"), keys("Mamie", "03 87 00 00 01", "home"))
        val (shown, hidden) = SharedDuplicates.split(own, listOf(
            "1" to keys("Jean Dupont", "+33 6 12 34 56 78"), "2" to keys("Papi", "0387000001", "home"), "3" to keys("Mamie", "0033387000001", "home"),
            "4" to keys("Zoé", "0600000001", mail = "Zoe@example.invalid"), "5" to keys("Zoé T", "0600000002", mail = "zoe@example.invalid")))
        assertEquals(listOf("2", "4"), shown)
        assertEquals(listOf("1", "3", "5"), hidden)
    }

    private companion object { const val CONTACT = PimSyncObjects.CONTACT_PREFIX }
}
