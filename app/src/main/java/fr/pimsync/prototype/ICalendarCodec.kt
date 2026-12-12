package fr.pimsync.prototype

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Un événement d'agenda, indépendant d'Android. Les heures sont en millisecondes UTC.
 * Journée entière : [startMillis] et [endMillis] sont à minuit UTC et [endMillis] est exclusif (comme Android).
 * [recurrenceId] n'est rempli que pour une exception (occurrence modifiée ou annulée d'une série).
 */
data class PimEvent(
    val uid: String = "",
    val title: String = "",
    val location: String = "",
    val description: String = "",
    val startMillis: Long,
    val endMillis: Long,
    val allDay: Boolean = false,
    val timeZone: String = "UTC",
    val rrule: String = "",
    val exdates: List<Long> = emptyList(),
    /** Minutes avant le début, une entrée par rappel. */
    val reminders: List<Int> = emptyList(),
    val free: Boolean = false,
    /** CONFIRMED, TENTATIVE, CANCELLED ou vide. */
    val status: String = "",
    val recurrenceId: Long? = null
)

/** Un événement et ses exceptions : c'est l'objet inscrit au journal (un seul VCALENDAR par série). */
data class PimEventSeries(val master: PimEvent, val exceptions: List<PimEvent> = emptyList())

/** Lecture et écriture iCalendar (RFC 5545), limitées aux champs que PIMSync synchronise. */
object ICalendarCodec {
    private const val DAY = 24L * 60L * 60L * 1000L

    /** [calendarId] : agenda PIMSync de la série, écrit en `X-PIMSYNC-CALENDAR` (charge utile du journal seulement). */
    fun encode(series: PimEventSeries, stampMillis: Long = System.currentTimeMillis(), calendarId: String? = null): String =
        encodeCalendar(listOf(series), stampMillis, calendarId)

    fun encodeCalendar(all: List<PimEventSeries>, stampMillis: Long = System.currentTimeMillis(), calendarId: String? = null): String {
        val lines = mutableListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//PIMSync//PIMSync//FR", "CALSCALE:GREGORIAN")
        for (series in all) {
            val master = series.master
            lines += event(master, master, stampMillis).let { lines ->
                if (calendarId == null) lines else lines.dropLast(1) + "X-PIMSYNC-CALENDAR:$calendarId" + lines.last()
            }
            series.exceptions.forEach { lines += event(it.copy(uid = master.uid), master, stampMillis) }
        }
        lines += "END:VCALENDAR"
        return lines.joinToString("") { fold(it) + "\r\n" }
    }

    private fun event(e: PimEvent, master: PimEvent, stamp: Long): List<String> = buildList {
        add("BEGIN:VEVENT")
        add("UID:" + escape(e.uid))
        add("DTSTAMP:" + utc(stamp))
        e.recurrenceId?.let { add("RECURRENCE-ID" + dateValue(it, master.allDay, master.timeZone)) }
        add("DTSTART" + dateValue(e.startMillis, e.allDay, e.timeZone))
        add("DTEND" + dateValue(maxOf(e.endMillis, e.startMillis + if (e.allDay) DAY else 0L), e.allDay, e.timeZone))
        if (e.title.isNotEmpty()) add("SUMMARY:" + escape(e.title))
        if (e.location.isNotEmpty()) add("LOCATION:" + escape(e.location))
        if (e.description.isNotEmpty()) add("DESCRIPTION:" + escape(e.description))
        if (e.rrule.isNotBlank() && e.recurrenceId == null) {
            add("RRULE:" + e.rrule.trim())
            e.exdates.sorted().forEach { add("EXDATE" + dateValue(it, e.allDay, e.timeZone)) }
        }
        if (e.free) add("TRANSP:TRANSPARENT")
        if (e.status.isNotBlank()) add("STATUS:" + e.status)
        e.reminders.distinct().sorted().forEach { minutes ->
            add("BEGIN:VALARM"); add("ACTION:DISPLAY"); add("DESCRIPTION:Rappel")
            add("TRIGGER:" + if (minutes == 0) "PT0S" else "-PT${minutes}M")
            add("END:VALARM")
        }
        add("END:VEVENT")
    }

    /** « ;VALUE=DATE:20261224 », « :20261224T090000Z » ou « ;TZID=Europe/Paris:20261224T100000 ». */
    private fun dateValue(millis: Long, allDay: Boolean, zone: String): String = when {
        allDay -> ";VALUE=DATE:" + format(millis, "yyyyMMdd", "UTC")
        zone.isBlank() || zone == "UTC" || zone == "GMT" -> ":" + utc(millis)
        else -> ";TZID=$zone:" + format(millis, "yyyyMMdd'T'HHmmss", zone)
    }

    private fun utc(millis: Long) = format(millis, "yyyyMMdd'T'HHmmss'Z'", "UTC")

    fun format(millis: Long, pattern: String, zone: String): String =
        SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone(zone) }.format(millis)

    /** Lit un fichier .ics : les VEVENT sont regroupés par UID, les exceptions rattachées à leur série. */
    fun decode(text: String, defaultZone: String = TimeZone.getDefault().id): List<PimEventSeries> {
        val events = mutableListOf<PimEvent>()
        var props: MutableList<Property>? = null
        val alarms = mutableListOf<List<Property>>()
        var alarm: MutableList<Property>? = null
        var depth = 0 // composants inconnus imbriqués dans un VEVENT (ignorés)
        for (line in unfold(text)) {
            val p = parse(line) ?: continue
            val upper = p.value.uppercase(Locale.ROOT)
            when {
                p.name == "BEGIN" && upper == "VEVENT" && props == null -> { props = mutableListOf(); alarms.clear() }
                p.name == "BEGIN" && upper == "VALARM" && props != null -> alarm = mutableListOf()
                p.name == "END" && upper == "VALARM" && alarm != null -> { alarms += alarm; alarm = null }
                p.name == "BEGIN" && props != null -> depth++
                p.name == "END" && upper != "VEVENT" && props != null && depth > 0 -> depth--
                p.name == "END" && upper == "VEVENT" && props != null -> {
                    toEvent(props, alarms, defaultZone)?.let(events::add)
                    props = null
                }
                alarm != null -> alarm.add(p)
                props != null && depth == 0 -> props.add(p)
            }
        }
        val result = mutableListOf<PimEventSeries>()
        val byUid = linkedMapOf<String, MutableList<PimEvent>>()
        events.forEachIndexed { i, e -> byUid.getOrPut(e.uid.ifBlank { "sans-uid-$i" }) { mutableListOf() }.add(e) }
        for (group in byUid.values) {
            val master = group.firstOrNull { it.recurrenceId == null }
            if (master == null) {
                group.forEach { result += PimEventSeries(it.copy(recurrenceId = null)) }
            } else {
                result += PimEventSeries(master, group.filter { it.recurrenceId != null })
            }
        }
        return result
    }

    /** Une seule série attendue (charge utile du journal). */
    fun decodeOne(text: String): PimEventSeries =
        decode(text, "UTC").firstOrNull() ?: error("Aucun VEVENT dans la charge utile")

    private data class Property(val name: String, val params: Map<String, String>, val value: String)

    private fun toEvent(props: List<Property>, alarms: List<List<Property>>, defaultZone: String): PimEvent? {
        fun first(name: String) = props.firstOrNull { it.name == name }
        val start = first("DTSTART")?.let { parseTime(it, defaultZone) } ?: return null
        val end = first("DTEND")?.let { parseTime(it, defaultZone)?.millis }
            ?: first("DURATION")?.let { duration(it.value)?.let { d -> start.millis + d } }
            ?: (start.millis + if (start.allDay) DAY else 0L)
        val exdates = props.filter { it.name == "EXDATE" }.flatMap { p ->
            p.value.split(',').mapNotNull { v -> parseTime(p.copy(value = v.trim()), defaultZone)?.millis }
        }
        val reminders = alarms.mapNotNull { alarm ->
            val trigger = alarm.firstOrNull { it.name == "TRIGGER" } ?: return@mapNotNull null
            val offset = if (trigger.params["VALUE"].equals("DATE-TIME", true)) {
                parseTime(trigger, defaultZone)?.millis?.let { it - start.millis }
            } else {
                duration(trigger.value)?.let { if (trigger.params["RELATED"].equals("END", true)) it + (end - start.millis) else it }
            } ?: return@mapNotNull null
            (-offset / 60_000L).coerceIn(0L, 60L * 24L * 28L).toInt()
        }
        return PimEvent(
            uid = first("UID")?.value?.let(::unescape).orEmpty(),
            title = first("SUMMARY")?.value?.let(::unescape).orEmpty(),
            location = first("LOCATION")?.value?.let(::unescape).orEmpty(),
            description = first("DESCRIPTION")?.value?.let(::unescape).orEmpty(),
            startMillis = start.millis,
            endMillis = maxOf(end, start.millis),
            allDay = start.allDay,
            timeZone = if (start.allDay) "UTC" else start.zone,
            rrule = first("RRULE")?.value?.trim().orEmpty(),
            exdates = exdates.distinct(),
            reminders = reminders.distinct(),
            free = first("TRANSP")?.value.equals("TRANSPARENT", true),
            status = first("STATUS")?.value?.uppercase(Locale.ROOT)?.takeIf { it in setOf("CONFIRMED", "TENTATIVE", "CANCELLED") }.orEmpty(),
            recurrenceId = first("RECURRENCE-ID")?.let { parseTime(it, defaultZone)?.millis }
        )
    }

    /** Une date iCalendar seule (« 20261224 », « 20261224T090000Z » ou heure locale de [zone]). */
    fun parseDateValue(value: String, zone: String): Long? = parseTime(Property("X", mapOf("TZID" to zone), value), zone)?.millis

    private data class Time(val millis: Long, val allDay: Boolean, val zone: String)

    private fun parseTime(p: Property, defaultZone: String): Time? {
        val v = p.value.trim()
        if (p.params["VALUE"].equals("DATE", true) || Regex("\\d{8}").matches(v)) {
            return parseWith(v.take(8), "yyyyMMdd", "UTC")?.let { Time(it, true, "UTC") }
        }
        if (v.endsWith("Z") || v.endsWith("z")) return parseWith(v.dropLast(1), "yyyyMMdd'T'HHmmss", "UTC")?.let { Time(it, false, "UTC") }
        val zone = p.params["TZID"]?.let(::zoneOrNull) ?: defaultZone
        return parseWith(v, "yyyyMMdd'T'HHmmss", zone)?.let { Time(it, false, zone) }
    }

    /** Identifiant Olson reconnu, sinon null (les noms Windows ou personnalisés retombent sur le fuseau local). */
    fun zoneOrNull(id: String): String? {
        val clean = id.trim().trim('"').removePrefix("/")
        if (clean.isEmpty()) return null
        if (clean.equals("UTC", true) || clean.equals("GMT", true) || clean.equals("Etc/UTC", true)) return "UTC"
        return TimeZone.getTimeZone(clean).id.takeIf { it == clean }
    }

    private fun parseWith(value: String, pattern: String, zone: String): Long? = try {
        SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone(zone); isLenient = false }.parse(value)?.time
    } catch (_: Exception) {
        null
    }

    /** Durée RFC 5545 (« -PT15M », « P1D », « P1W », « PT3600S »…) en millisecondes. */
    fun duration(value: String): Long? {
        val m = Regex("([+-])?P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?")
            .matchEntire(value.trim().uppercase(Locale.ROOT)) ?: return null
        fun g(i: Int) = m.groupValues[i].toLongOrNull() ?: 0L
        val seconds = g(2) * 7 * 86400 + g(3) * 86400 + g(4) * 3600 + g(5) * 60 + g(6)
        return (if (m.groupValues[1] == "-") -seconds else seconds) * 1000L
    }

    private fun unfold(text: String): List<String> {
        val out = mutableListOf<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && out.isNotEmpty()) out[out.size - 1] += raw.substring(1)
            else if (raw.isNotEmpty()) out += raw
        }
        return out
    }

    private fun parse(line: String): Property? {
        var inQuotes = false
        var colon = -1
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') inQuotes = !inQuotes
            if (c == ':' && !inQuotes) { colon = i; break }
        }
        if (colon <= 0) return null
        val head = line.substring(0, colon).split(';')
        val params = head.drop(1).mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq).uppercase(Locale.ROOT) to part.substring(eq + 1).trim('"')
        }.toMap()
        return Property(head[0].uppercase(Locale.ROOT).substringAfter('.'), params, line.substring(colon + 1))
    }

    fun escape(value: String) = value.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
        .replace("\r\n", "\\n").replace("\n", "\\n")

    fun unescape(value: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                val n = value[i + 1]
                out.append(if (n == 'n' || n == 'N') '\n' else n)
                i += 2
            } else {
                out.append(c); i++
            }
        }
        return out.toString()
    }

    /** Coupe à 75 octets UTF-8 sans casser un caractère. */
    private fun fold(line: String): String {
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val chars = Character.charCount(cp)
            val size = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + size > 75) { out.append("\r\n "); bytes = 1 }
            out.appendCodePoint(cp)
            bytes += size
            i += chars
        }
        return out.toString()
    }

    /** Champs lisibles pour comparer deux versions dans l'écran des conflits. */
    fun fields(series: PimEventSeries): Map<String, String> {
        val e = series.master
        val zone = if (e.allDay) "UTC" else e.timeZone
        val pattern = if (e.allDay) "dd/MM/yyyy" else "dd/MM/yyyy HH:mm"
        val shownEnd = if (e.allDay) e.endMillis - DAY else e.endMillis
        return linkedMapOf(
            "Titre" to e.title,
            "Début" to format(e.startMillis, pattern, zone),
            "Fin" to format(maxOf(shownEnd, e.startMillis), pattern, zone),
            "Journée entière" to if (e.allDay) "oui" else "non",
            "Fuseau" to if (e.allDay) "" else e.timeZone,
            "Lieu" to e.location,
            "Description" to e.description,
            "Répétition" to e.rrule,
            "Occurrences retirées" to e.exdates.size.takeIf { it > 0 }?.toString().orEmpty(),
            "Occurrences modifiées" to series.exceptions.size.takeIf { it > 0 }?.toString().orEmpty(),
            "Rappels" to e.reminders.sorted().joinToString(", ") { "$it min avant" },
            "Disponibilité" to if (e.free) "libre" else "occupé",
            "Statut" to e.status
        )
    }

    /** Minuit UTC du jour civil de [millis] dans [zone] (normalisation des journées entières venues d'ailleurs). */
    fun utcMidnight(millis: Long, zone: String): Long {
        val local = Calendar.getInstance(TimeZone.getTimeZone(zone)).apply { timeInMillis = millis }
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
    }
}
