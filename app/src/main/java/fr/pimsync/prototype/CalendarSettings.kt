package fr.pimsync.prototype

import android.content.Context

/** Réglages locaux des agendas (jamais synchronisés) : mode sur cet appareil et clé des agendas privés. */
object CalendarSettings {
    private fun prefs(context: Context) = context.getSharedPreferences("pimsync-prototype", Context.MODE_PRIVATE)

    fun mode(context: Context, defId: String): CalendarMode =
        prefs(context).getString("calendar_mode_$defId", null)?.let { runCatching { CalendarMode.valueOf(it) }.getOrNull() }
            ?: CalendarMode.EDITABLE

    fun setMode(context: Context, defId: String, mode: CalendarMode) {
        prefs(context).edit().putString("calendar_mode_$defId", mode.name).apply()
    }

    /** Clé dérivée du mot de passe, gardée dans les préférences privées de l'appli sur cet appareil. */
    fun key(context: Context, defId: String): ByteArray? =
        prefs(context).getString("calendar_key_$defId", null)?.let { runCatching { CalendarCrypto.keyFromText(it) }.getOrNull() }

    /**
     * Clé valable pour l'état actuel de l'agenda. Après un retrait puis un nouveau mot de passe, un téléphone garde
     * l'ancienne clé : elle ne doit ni ouvrir l'agenda ni servir à chiffrer.
     */
    fun key(context: Context, def: CalendarDef): ByteArray? =
        if (def.isPrivate) key(context, def.objectId)?.takeIf { CalendarCrypto.matches(it, def.check) } else null

    fun setKey(context: Context, defId: String, key: ByteArray?) {
        prefs(context).edit().apply {
            if (key == null) remove("calendar_key_$defId") else putString("calendar_key_$defId", CalendarCrypto.keyToText(key))
        }.apply()
    }

    fun birthdays(context: Context) = prefs(context).getBoolean(PimSyncCalendar.PREFERENCE_BIRTHDAYS, false)

    /** Agenda affiché sur cet appareil ? (masqué, ou privé sans le bon mot de passe : non). */
    fun visible(context: Context, def: CalendarDef): Boolean =
        mode(context, def.objectId) != CalendarMode.HIDDEN && (!def.isPrivate || key(context, def) != null)
}
