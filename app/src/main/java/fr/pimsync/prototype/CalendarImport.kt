package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract.Events
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import fr.pimsync.prototype.UiKit.dp
import java.text.DateFormat
import java.util.Date

/**
 * Ajout d'événements au calendrier PIMSync : depuis un fichier .ics, ou depuis un autre calendrier
 * (copie, ou déplacement : l'original n'est supprimé qu'après la copie).
 * Les événements sont créés « à envoyer » : la synchro suivante les inscrit au journal.
 */
object CalendarImport {
    /** Ajoute les séries ; ignore celles dont l'UID existe déjà dans un agenda PIMSync ou dans [alreadyKnown]. Bloquant. */
    fun addSeries(context: Context, all: List<PimEventSeries>, alreadyKnown: Set<String> = emptySet()): Pair<Int, Int> {
        val calendarId = PimSyncCalendar.importTarget(context)
        val known = alreadyKnown.toMutableSet()
        val ours = PimSyncCalendar.ourCalendars(context).filterValues { PimSyncCalendar.defIdOf(it) != null }.keys + calendarId
        context.contentResolver.query(Events.CONTENT_URI, arrayOf(Events.UID_2445),
            "${Events.CALENDAR_ID} IN (${ours.joinToString(",")}) AND ${Events.DELETED} = 0", null, null
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(known::add) }
        var added = 0
        var skipped = 0
        for (series in all) {
            if (series.master.uid.isNotBlank() && series.master.uid in known) { skipped++; continue }
            PimSyncCalendar.writeSeries(context, calendarId, null, series, null, null)
            known += series.master.uid
            added++
        }
        if (added > 0) PimSyncCalendar.requestSync()
        return added to skipped
    }

    fun pickerIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/calendar", "text/x-vcalendar", "application/ics", "application/octet-stream"))
    }

    fun forwardIcs(context: Context, uri: Uri) {
        context.startActivity(Intent(context, CalendarImportActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            setDataAndType(uri, "text/calendar")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    /** Écran « Déplacer des événements vers PIMSync » : calendrier source, cases à cocher, copie ou déplacement. */
    fun showMove(activity: Activity) {
        if (!PimSyncCalendar.ready(activity)) { toast(activity, PimSyncCalendar.notReadyMessage); return }
        background(activity, "Lecture des agendas…", { PimSyncCalendar.otherCalendars(activity) }) { calendars ->
            if (calendars.isEmpty()) { toast(activity, "Aucun autre agenda trouvé sur ce téléphone."); return@background }
            AlertDialog.Builder(activity)
                .setTitle("Depuis quel agenda ?")
                .setItems(calendars.map { c -> c.name + (c.accountName?.takeIf { it != c.name }?.let { " — $it" } ?: "") }.toTypedArray()) { _, which ->
                    val calendar = calendars[which]
                    background(activity, "Lecture des événements…", { PimSyncCalendar.eventsOf(activity, calendar.id) }) { events -> chooseEvents(activity, calendar, events) }
                }
                .setNegativeButton("Annuler", null)
                .show()
        }
    }

    private fun chooseEvents(activity: Activity, calendar: PimSyncCalendar.CalendarInfo, events: List<PimSyncCalendar.EventRow>) = with(activity) {
        if (events.isEmpty()) { toast(activity, "Cet agenda ne contient aucun événement."); return@with }
        val format = DateFormat.getDateInstance(DateFormat.SHORT)
        fun label(e: PimSyncCalendar.EventRow): String {
            val day = if (e.allDay) ICalendarCodec.format(e.start, "dd/MM/yyyy", "UTC") else format.format(Date(e.start))
            return "$day — ${e.title}" + if (e.recurring) " (répétitif)" else ""
        }
        val checked = linkedSetOf<Long>()
        var visible = events
        lateinit var dialog: AlertDialog
        val list = ListView(activity).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE; divider = null }
        val all = CheckBox(activity).apply { buttonTintList = UiKit.checkedTint(); minHeight = dp(44) }
        fun refresh() {
            all.isChecked = visible.isNotEmpty() && visible.all { it.id in checked }
            all.text = if (visible.isEmpty()) "Aucun événement trouvé" else "Tout cocher (${visible.size})"
            all.isEnabled = visible.isNotEmpty()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply { isEnabled = checked.isNotEmpty(); text = if (checked.isEmpty()) "Suivant" else "Suivant (${checked.size})" }
        }
        fun show(query: String) {
            visible = events.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }
            list.adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_multiple_choice, visible.map(::label))
            visible.forEachIndexed { index, event -> list.setItemChecked(index, event.id in checked) }
            refresh()
        }
        list.setOnItemClickListener { _, _, position, _ ->
            if (list.isItemChecked(position)) checked += visible[position].id else checked -= visible[position].id
            refresh()
        }
        all.setOnClickListener {
            if (all.isChecked) checked += visible.map { it.id } else checked -= visible.map { it.id }.toSet()
            visible.forEachIndexed { index, event -> list.setItemChecked(index, event.id in checked) }
            refresh()
        }
        val search = EditText(activity).apply {
            hint = "Rechercher un titre"
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = show(s.toString())
            })
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle("${calendar.name} : ${events.size} événement(s)")
            .setView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(6), dp(18), 0)
                addView(search, UiKit.matchWidth())
                addView(all, UiKit.matchWidth())
                addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            })
            .setPositiveButton("Suivant") { _, _ -> chooseTarget(activity, events.filter { it.id in checked }) }
            .setNegativeButton("Annuler", null)
            .show()
        show("")
    }

    private fun chooseTarget(activity: Activity, selected: List<PimSyncCalendar.EventRow>) =
        background(activity, "Lecture des agendas…", { PimSyncCalendar.moveTargets(activity).ifEmpty { listOf(PimSyncCalendar.importTarget(activity)).map { PimSyncCalendar.CalendarInfo(it, "PIMSync", null, null) } } }) { targets ->
            if (targets.size == 1) { chooseMode(activity, selected, targets.single()); return@background }
            AlertDialog.Builder(activity).setTitle("Vers quel agenda ?")
                .setItems(targets.map { it.name }.toTypedArray()) { _, which -> chooseMode(activity, selected, targets[which]) }
                .setNegativeButton("Annuler", null).show()
        }

    private fun chooseMode(activity: Activity, selected: List<PimSyncCalendar.EventRow>, target: PimSyncCalendar.CalendarInfo) {
        AlertDialog.Builder(activity)
            .setTitle("${selected.size} événement(s) vers « ${target.name} »")
            .setMessage("Copier garde l’original. Déplacer supprime l’original de son agenda une fois la copie faite.")
            .setPositiveButton("Déplacer") { _, _ -> run(activity, selected, target, move = true) }
            .setNeutralButton("Copier") { _, _ -> run(activity, selected, target, move = false) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun run(activity: Activity, selected: List<PimSyncCalendar.EventRow>, target: PimSyncCalendar.CalendarInfo, move: Boolean) {
        toast(activity, "Copie en cours…")
        background(activity, "Copie des événements…", {
            var copied = 0
            var removed = 0
            val failures = mutableListOf<String>()
            // Le réglage a pu changer pendant le choix : la synchro retirerait les événements après la suppression des originaux.
            check(PimSyncCalendar.moveTargets(activity).any { it.id == target.id }) { "l’agenda « ${target.name} » n’est plus modifiable sur ce téléphone." }
            for (event in selected) {
                try {
                    PimSyncCalendar.writeSeries(activity, target.id, null, PimSyncCalendar.readSeries(activity, event.id), null, null)
                    copied++
                } catch (error: Exception) {
                    failures += "${event.title} : ${error.message ?: error.javaClass.simpleName}"
                    continue
                }
                if (move) {
                    try {
                        if (activity.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, event.id), null, null) > 0) removed++
                        else failures += "${event.title} : copié, mais l’original n’a pas pu être supprimé."
                    } catch (error: Exception) {
                        failures += "${event.title} : copié, mais l’original n’a pas pu être supprimé (${error.message})."
                    }
                }
            }
            if (copied > 0) PimSyncCalendar.requestSync()
            buildString {
                append("$copied événement(s) copié(s) dans « ${target.name} ».")
                if (move) append(" $removed original(aux) supprimé(s).")
                if (failures.isNotEmpty()) append("\n\nProblèmes :\n" + failures.take(10).joinToString("\n"))
            }
        }) { message ->
            AlertDialog.Builder(activity).setTitle("Agenda PIMSync").setMessage(message).setPositiveButton("OK", null).show()
        }
    }

    private fun <T> background(activity: Activity, label: String, work: () -> T, done: (T) -> Unit) {
        Busy.thread("pimsync-calendar", label) {
            val outcome = runCatching(work)
            activity.runOnUiThread {
                outcome.onSuccess(done).onFailure { toast(activity, "Impossible : ${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    private fun toast(context: Context, message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

/** Reçoit un fichier .ics (ouvert ou partagé depuis une autre appli) et l'ajoute à l'agenda PIMSync après confirmation. */
class CalendarImportActivity : Activity() {
    private val dialogTheme = android.R.style.Theme_Material_Light_Dialog_Alert

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PimSyncCalendar.ready(this)) { finishWith(PimSyncCalendar.notReadyMessage); return }
        val sources = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        val inline = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.contains("BEGIN:VCALENDAR", ignoreCase = true) }
        Busy.thread("pimsync-ics-read", "Lecture du fichier…") {
            val result = runCatching {
                (sources.map { uri -> contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty() } +
                    listOfNotNull(inline)).flatMap { ICalendarCodec.decode(it) }
            }
            runOnUiThread { result.onSuccess(::confirm).onFailure { finishWith("Fichier .ics illisible : ${it.message ?: it.javaClass.simpleName}") } }
        }
    }

    private fun confirm(all: List<PimEventSeries>) {
        if (all.isEmpty()) { finishWith("Aucun événement trouvé dans ce fichier."); return }
        val preview = all.take(8).joinToString("\n") { "• ${it.master.title.ifBlank { "(sans titre)" }}" } +
            if (all.size > 8) "\n… et ${all.size - 8} autre(s)" else ""
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Ajouter ${all.size} événement(s) à l’agenda PIMSync ?")
            .setMessage(preview)
            .setNegativeButton("Annuler") { _, _ -> finish() }
            .setPositiveButton("Ajouter") { _, _ -> import(all) }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun import(all: List<PimEventSeries>) {
        Busy.thread("pimsync-ics-import", "Import en cours…") {
            val message = runCatching {
                val (added, skipped) = CalendarImport.addSeries(applicationContext, all)
                "$added événement(s) ajouté(s) à PIMSync." + if (skipped > 0) " $skipped déjà présent(s), ignoré(s)." else ""
            }.getOrElse { "Import impossible : ${it.message ?: it.javaClass.simpleName}" }
            runOnUiThread { finishWith(message) }
        }
    }

    @Suppress("DEPRECATION")
    private fun stream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun finishWith(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
