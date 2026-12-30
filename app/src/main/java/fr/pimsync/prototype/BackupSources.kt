package fr.pimsync.prototype

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.util.UUID

/** Ce que l'utilisateur peut cocher pour la sauvegarde : PIMSync, les réglages, puis chaque autre compte et chaque autre agenda. */
object BackupSources {
    const val CONTACTS = "pimsync-contacts"
    const val CALENDARS = "pimsync-agendas"
    const val SETTINGS = "reglages"
    /** Éléments décochés pour la sauvegarde. Un compte ajouté plus tard au téléphone est donc sauvegardé d'office. */
    private const val PREFERENCE_EXCLUDED = "backup_excluded"

    /** Compte ou agenda extérieur à PIMSync ; [read] lit son contenu, hors du fil principal. */
    class Source(val id: String, val label: String, val kind: BackupOther.Kind, val count: Int, val read: () -> ByteArray)

    private fun prefs(context: Context) = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)

    /** Choix de la sauvegarde, indépendant des interrupteurs de l'export. */
    fun isIncluded(context: Context, id: String): Boolean =
        id !in prefs(context).getStringSet(PREFERENCE_EXCLUDED, null).orEmpty()

    /** [shown] : ce qui était proposé. Un compte décoché mais absent aujourd'hui (carte SIM retirée) le reste. */
    fun save(context: Context, shown: Collection<String>, checked: Set<String>) {
        val before = prefs(context).getStringSet(PREFERENCE_EXCLUDED, null).orEmpty()
        prefs(context).edit().putStringSet(PREFERENCE_EXCLUDED, before - shown.toSet() + (shown - checked)).apply()
    }

    /** Autres comptes et agendas du téléphone, selon les autorisations accordées. Bloquant. */
    fun others(context: Context): List<Source> {
        val contacts = if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) emptyList()
        else ContactImportUi(context).loadAccounts().map { account ->
            Source("$CONTACT_ID${account.type}|${account.name}", account.label, BackupOther.Kind.CONTACTS, account.contacts.size) {
                val adapter = PimSyncContactsSyncAdapter(context.applicationContext)
                ContactExport.join(account.contacts.map { VCardCodec.encode(adapter.readCardForImport(it.rawContactId)) }).toByteArray()
            }
        }
        val calendars = if (!PimSyncCalendar.hasPermissions(context)) emptyList()
        else PimSyncCalendar.otherCalendars(context).mapNotNull { calendar ->
            val events = PimSyncCalendar.eventsOf(context, calendar.id)
            if (events.isEmpty()) return@mapNotNull null
            val account = calendar.accountName?.takeIf { it != calendar.name }?.let { " ($it)" }.orEmpty()
            Source("$CALENDAR_ID${calendar.accountType}|${calendar.accountName}|${calendar.name}", calendar.name + account, BackupOther.Kind.CALENDAR, events.size) {
                ICalendarCodec.encodeCalendar(events.map { withUid(PimSyncCalendar.readSeries(context, it.id)) }).toByteArray()
            }
        }
        return contacts + calendars
    }

    /** Sans identifiant, deux événements seraient relus comme un seul ; celui-ci reste le même d'une sauvegarde à l'autre. */
    fun withUid(series: PimEventSeries): PimEventSeries {
        val event = series.master
        if (event.uid.isNotBlank()) return series
        val seed = "${event.title}|${event.startMillis}|${event.endMillis}|${event.location}"
        return series.copy(master = event.copy(uid = UUID.nameUUIDFromBytes(seed.toByteArray()).toString()))
    }

    private const val CONTACT_ID = "contacts|"
    private const val CALENDAR_ID = "agenda|"
}
