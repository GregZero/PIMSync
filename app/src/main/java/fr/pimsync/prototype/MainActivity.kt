package fr.pimsync.prototype

import android.app.Activity
import android.Manifest
import android.app.AlertDialog
import android.accounts.AccountManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.content.ContentResolver
import android.provider.ContactsContract
import android.view.WindowInsets
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.widget.FrameLayout
import androidx.documentfile.provider.DocumentFile
import fr.pimsync.prototype.UiKit.actionRow
import fr.pimsync.prototype.UiKit.card
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.primaryButton
import fr.pimsync.prototype.UiKit.rounded
import fr.pimsync.prototype.UiKit.secondaryButton
import fr.pimsync.prototype.UiKit.sectionTitle
import fr.pimsync.prototype.UiKit.stepLegend
import fr.pimsync.prototype.UiKit.switchRow
import fr.pimsync.prototype.UiKit.text
import fr.pimsync.engine.JournalLock
import fr.pimsync.engine.ObjectInspection
import fr.pimsync.engine.ObjectState
import fr.pimsync.engine.PimSyncEngine
import java.util.UUID
import java.util.Date
import java.text.DateFormat

class MainActivity : Activity() {
    private val preferences by lazy { getSharedPreferences("pimsync-prototype", MODE_PRIVATE) }
    private lateinit var deviceId: EditText
    private lateinit var sessionCode: EditText
    private lateinit var demoNoteText: EditText
    private lateinit var resultComment: EditText
    private lateinit var status: TextView
    private lateinit var guideProgress: TextView
    private lateinit var guideTitle: TextView
    private lateinit var guideInstructions: TextView
    private lateinit var guideExpected: TextView
    private lateinit var configSummary: TextView
    private lateinit var tabPages: List<View>
    private lateinit var tabButtons: List<Button>
    private lateinit var statusCard: LinearLayout
    private lateinit var homeDot: View
    private lateinit var homeTitle: TextView
    private lateinit var homeTime: TextView
    private lateinit var homeAction: Button
    private lateinit var contactCountView: TextView
    private lateinit var conflictCountView: TextView
    private lateinit var conflictBanner: LinearLayout
    private lateinit var conflictBannerText: TextView
    private lateinit var journalText: TextView
    private lateinit var exportJournalText: TextView
    private lateinit var folderValue: TextView
    private lateinit var commonValue: TextView
    private lateinit var tidyRow: View
    private lateinit var settingsPages: List<ScrollView>
    private lateinit var syncSummary: TextView
    private lateinit var backupSummary: TextView
    private lateinit var periodValue: TextView
    private lateinit var backupJournalText: TextView
    private val backupUi by lazy { BackupUi(this, { status.text = it }, ::refreshHome) }
    private lateinit var homeAuto: TextView
    private lateinit var agendaAuto: TextView
    private lateinit var agendaDot: View
    private lateinit var agendaTitle: TextView
    private lateinit var agendaTime: TextView
    private lateinit var eventCountView: TextView
    private lateinit var agendaConflictView: TextView
    private lateinit var agendaAction: Button
    private lateinit var agendaConflictRow: View
    private lateinit var agendaJournalText: TextView
    private lateinit var icsExportJournalText: TextView
    // Le synchroniseur tourne dans le même processus : l'écran se met à jour dès qu'il enregistre son résultat.
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { refreshHome() }
    }
    /** « il y a 5 min » doit avancer même si l'écran reste ouvert. */
    private val everyMinute = object : Runnable {
        override fun run() {
            refreshHome()
            window.decorView.postDelayed(this, 60_000L)
        }
    }
    private var pendingContactPreview = false
    private var selectedTree: Uri?
        get() = preferences.getString("tree_uri", null)?.let(Uri::parse)
        set(value) { preferences.edit().putString("tree_uri", value?.toString()).apply() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.statusBarColor = UiKit.GROUND
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.GROUND)
        }
        setContentView(root)

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            addView(text("PIMSync", 22f, bold = true))
            addView(text("v${BuildConfig.VERSION_NAME}", 14f, UiKit.MUTED).apply { setPadding(dp(8), 0, 0, 0) })
            // Passe sur deux lignes à côté de la version quand l'écran est étroit.
            addView(text("Personal Information Manager Sync", 9f, UiKit.MUTED).apply { setPadding(dp(8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        root.addView(BusyBar(this), UiKit.matchWidth())
        val pages = FrameLayout(this)
        root.addView(pages, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        status = text("", 14f, UiKit.TEXT).apply {
            background = rounded(Color.parseColor("#E8EEFB"), 12)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxLines = 8
            movementMethod = ScrollingMovementMethod()
            visibility = View.GONE
            contentDescription = "Message. Touche pour fermer."
            setOnClickListener { text = "" }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE
                }
            })
        }
        root.addView(status, UiKit.matchWidth().apply { setMargins(dp(12), dp(6), dp(12), dp(6)) })
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        root.addView(nav, UiKit.matchWidth())

        val homeScroll = pageScroll(buildHome())
        val agendaScroll = pageScroll(buildAgenda())
        val journalScroll = pageScroll(buildJournal())
        tabPages = listOf(homeScroll, agendaScroll, journalScroll, buildSettings())
        val syncScroll = settingsPages[SETTINGS_SYNC]
        tabPages.forEach { pages.addView(it) }
        tabButtons = listOf("Contact", "Agenda", "Journal", "Réglages").mapIndexed { index, label ->
            Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 13f
                background = null
                stateListAnimator = null
                minHeight = dp(52)
                setOnClickListener { if (index == SETTINGS_TAB) openSettings(0); showTab(index) }
            }.also { nav.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        }

        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safeAreas = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(
                    safeAreas.left,
                    safeAreas.top,
                    safeAreas.right,
                    maxOf(safeAreas.bottom, keyboard.bottom)
                )
                val focusedEditor = currentFocus as? EditText
                if (insets.isVisible(WindowInsets.Type.ime()) && focusedEditor != null) {
                    view.post { scrollFieldIntoView(syncScroll, focusedEditor) }
                }
                insets
            }
            root.requestApplyInsets()
        }
        listOf(deviceId).forEach { field ->
            val keepVisible = {
                syncScroll.postDelayed({ scrollFieldIntoView(syncScroll, field) }, 300L)
            }
            field.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) keepVisible() }
            field.setOnClickListener { keepVisible() }
        }
        PimSyncSchedule.applyPeriod(this)
        requestNotificationPermissionOnce()
        showTab(savedInstanceState?.getInt(STATE_TAB) ?: 0)
        openSettings(savedInstanceState?.getInt(STATE_SETTINGS) ?: 0)
        handleLaunchIntent(intent)
        updateStatus()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
    }

    /** Notification de conflit et raccourci « Synchroniser » de l'icône. */
    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(ConflictNotifier.EXTRA_OPEN_CONFLICTS, false) == true) {
            ContactConflictsUi(this).show()
        }
        if (intent?.action == ACTION_SYNC_SHORTCUT) {
            showTab(0)
            syncNow()
        }
    }

    private fun pageScroll(content: View) = ScrollView(this).apply {
        isFillViewport = true
        addView(content)
    }

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(4), dp(16), dp(24))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tabPages.indexOfFirst { it.visibility == View.VISIBLE }.coerceAtLeast(0))
        outState.putInt(STATE_SETTINGS, settingsPages.indexOfFirst { it.visibility == View.VISIBLE }.coerceAtLeast(0))
    }

    @Deprecated("Retour vers la liste des réglages")
    override fun onBackPressed() {
        if (tabPages[SETTINGS_TAB].visibility == View.VISIBLE && settingsPages[0].visibility != View.VISIBLE) openSettings(0)
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** 0 : la liste des réglages ; sinon une de ses fenêtres. */
    private fun openSettings(page: Int) {
        currentFocus?.let { field ->
            field.clearFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
        }
        settingsPages.forEachIndexed { index, view -> view.visibility = if (index == page) View.VISIBLE else View.GONE }
        settingsPages[page].scrollTo(0, 0)
    }

    private fun showTab(index: Int) {
        tabPages.forEachIndexed { i, view -> view.visibility = if (i == index) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { i, button ->
            button.setTextColor(if (i == index) UiKit.ACCENT else UiKit.MUTED)
            button.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        refreshHome()
    }

    private fun buildHome(): View = page().apply {
        // Carte d'état : la seule chose à regarder au quotidien.
        statusCard = card().apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                homeDot = View(context)
                addView(homeDot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) })
                homeTitle = text("", 18f, bold = true)
                addView(homeTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                homeTime = text("", 13f, UiKit.MUTED)
                addView(homeTime)
            })
            val stats = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            contactCountView = text("–", 22f, bold = true)
            conflictCountView = text("–", 22f, bold = true)
            stats.addView(stat(contactCountView, "contacts PIMSync"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10) })
            stats.addView(stat(conflictCountView, "conflits"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stats, UiKit.matchWidth(dp(14)))
            homeAction = primaryButton("Synchroniser maintenant") {
                when {
                    selectedTree == null -> chooseFolder()
                    contactsActive() -> syncNow()
                    else -> enablePimSyncAccount()
                }
            }
            addView(homeAction, UiKit.matchWidth(dp(14)))
            homeAuto = autoLine(PimSyncAccount.AUTHORITY)
            addView(homeAuto, UiKit.matchWidth(dp(6)))
        }
        addView(statusCard, UiKit.matchWidth(dp(6)))

        conflictBanner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(UiKit.WARN_BG, 14, UiKit.WARN_BORDER)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { ContactConflictsUi(this@MainActivity).show() }
            conflictBannerText = text("", 15f, UiKit.WARN_TEXT, bold = true)
            addView(conflictBannerText)
            addView(text("Touche pour choisir la version à garder", 13f, UiKit.WARN_TEXT))
        }
        addView(conflictBanner, UiKit.matchWidth(dp(14)))

        addView(sectionTitle("Contacts"))
        addView(actionRow("Partager avec mes proches", "Contacts et agendas à partager, dossier Commun") { openSharing() }, UiKit.matchWidth(0))
        addView(actionRow("Déplacer vers PIMSync", "Depuis Google, SIM ou l’appareil") { ContactImportUi(this@MainActivity).show() }, UiKit.matchWidth(dp(10)))
        addView(actionRow("Nouveau contact PIMSync", "Ouvre Contacts, compte déjà choisi") { openPimSyncContactEditor() }, UiKit.matchWidth(dp(10)))
        addView(text(
            "Astuce : dans Contacts, ouvre une fiche puis Partager › PIMSync pour la copier sans passer par cet écran. " +
                "Appui long sur l’icône PIMSync : Synchroniser ou Déplacer des contacts.",
            13f, UiKit.MUTED
        ).apply { setPadding(dp(4), dp(14), dp(4), 0) })
    }

    /** État de la synchro automatique ; la toucher ouvre le réglage qui la bloque. */
    private fun autoLine(authority: String) = text("", 13f, UiKit.MUTED).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        background = UiKit.rowRipple()
        setOnClickListener {
            when (PimSyncSchedule.status(this@MainActivity, authority).fix) {
                PimSyncSchedule.Fix.PERIOD -> chooseSyncPeriod()
                PimSyncSchedule.Fix.BATTERY -> requestNoBatteryRestriction()
                PimSyncSchedule.Fix.ANDROID_SYNC -> try { startActivity(Intent(Settings.ACTION_SYNC_SETTINGS)) } catch (_: Exception) {
                    status.text = "Ouvre les réglages Android, rubrique Comptes, puis active la synchronisation automatique."
                }
                PimSyncSchedule.Fix.NONE -> Unit
            }
        }
    }

    private fun showAuto(line: TextView, authority: String, enabled: Boolean) {
        line.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) return
        val state = PimSyncSchedule.status(this, authority)
        line.text = state.text
        line.setTextColor(if (state.warning) UiKit.WARN else UiKit.MUTED)
        line.isClickable = state.fix != PimSyncSchedule.Fix.NONE
    }

    private fun stat(value: TextView, label: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(UiKit.GROUND, 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        addView(value)
        addView(text(label, 12f, UiKit.MUTED))
    }

    private fun buildAgenda(): View = page().apply {
        addView(card().apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                agendaDot = View(context)
                addView(agendaDot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) })
                agendaTitle = text("", 18f, bold = true)
                addView(agendaTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                agendaTime = text("", 13f, UiKit.MUTED)
                addView(agendaTime)
            })
            val stats = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            eventCountView = text("–", 22f, bold = true)
            agendaConflictView = text("–", 22f, bold = true)
            stats.addView(stat(eventCountView, "événements PIMSync"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10) })
            stats.addView(stat(agendaConflictView, "conflits"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stats, UiKit.matchWidth(dp(14)))
            agendaAction = primaryButton("Synchroniser l’agenda") {
                when {
                    selectedTree == null -> chooseFolder()
                    PimSyncCalendar.ready(this@MainActivity) -> { PimSyncCalendar.requestSync(); status.text = "Synchronisation de l’agenda demandée." }
                    else -> enableCalendar()
                }
            }
            addView(agendaAction, UiKit.matchWidth(dp(14)))
            agendaAuto = autoLine(android.provider.CalendarContract.AUTHORITY)
            addView(agendaAuto, UiKit.matchWidth(dp(6)))
        }, UiKit.matchWidth(dp(6)))
        agendaConflictRow = actionRow("Régler les conflits", "Choisir la version à garder") { ContactConflictsUi(this@MainActivity).show() }
        addView(agendaConflictRow, UiKit.matchWidth(dp(10)))
        addView(sectionTitle("Agenda"))
        addView(actionRow("Gérer les agendas", "Couleurs, droits, mot de passe, anniversaires") { openCalendarManager() }, UiKit.matchWidth())
        addView(actionRow("Partager avec mes proches", "Contacts et agendas à partager, dossier Commun") { openSharing() }, UiKit.matchWidth(dp(10)))
        addView(actionRow("Déplacer vers PIMSync", "Depuis Google, Samsung ou l’appareil") { CalendarImport.showMove(this@MainActivity) }, UiKit.matchWidth(dp(10)))
        addView(actionRow("Nouvel événement", "Ouvre l’agenda : choisis le calendrier PIMSync") { openNewEvent() }, UiKit.matchWidth(dp(10)))
        addView(text(
            "Les agendas PIMSync apparaissent dans Google Agenda, Samsung Agenda ou Etar sous le compte PIMSync. " +
                "L’import va dans l’agenda « PIMSync » ; change ensuite l’agenda d’un événement dans ton appli Agenda. " +
                "Pris en charge : titre, lieu, description, horaires, journée entière, fuseau, répétitions, rappels. " +
                "Les invités ne sont pas synchronisés.",
            13f, UiKit.MUTED
        ).apply { setPadding(dp(4), dp(14), dp(4), 0) })
    }

    private fun buildJournal(): View = page().apply {
        addView(sectionTitle("Dernière synchronisation"))
        journalText = text("", 15f).apply { setTextIsSelectable(true) }
        addView(card().apply { addView(journalText) }, UiKit.matchWidth())
        addView(secondaryButton("Actualiser") { refreshHome() }, UiKit.matchWidth(dp(10)))
        addView(secondaryButton("Régler les conflits") { ContactConflictsUi(this@MainActivity).show() }, UiKit.matchWidth(dp(10)))
        addView(sectionTitle("Dernière synchronisation de l’agenda"))
        agendaJournalText = text("", 15f).apply { setTextIsSelectable(true) }
        addView(card().apply { addView(agendaJournalText) }, UiKit.matchWidth())
        addView(sectionTitle("Dernière sauvegarde"))
        backupJournalText = text("", 15f)
        addView(card().apply { addView(backupJournalText) }, UiKit.matchWidth())
        addView(sectionTitle("Dernier export .vcf"))
        exportJournalText = text("", 15f)
        addView(card().apply { addView(exportJournalText) }, UiKit.matchWidth())
        addView(sectionTitle("Dernier export .ics"))
        icsExportJournalText = text("", 15f)
        addView(card().apply { addView(icsExportJournalText) }, UiKit.matchWidth())
    }

    /** Une liste courte ; chaque ligne ouvre sa fenêtre (découpage vu avec Greg). Imports et exports ne sont qu'ici, ensemble. */
    private fun buildSettings(): View = FrameLayout(this).apply {
        fun sub(title: String, build: LinearLayout.() -> Unit) = pageScroll(page().apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Button(context).apply {
                    text = "←"
                    textSize = 22f
                    contentDescription = "Retour aux réglages"
                    background = null
                    setTextColor(UiKit.TEXT)
                    setOnClickListener { openSettings(0) }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                addView(text(title, 20f, bold = true))
            })
            build()
        })
        settingsPages = listOf(pageScroll(buildSettingsList()), sub("Synchronisation") { addSyncSettings() }, sub("Import / export") { addTransfers() },
            sub("Sauvegarde") { backupUi.addTo(this) }, sub("Aide et diagnostic") { addDiagnostics() })
        settingsPages.forEach { addView(it) }
    }

    private fun buildSettingsList() = page().apply {
        addView(sectionTitle("Réglages"))
        syncSummary = text("", 13f, UiKit.MUTED)
        commonValue = text("", 13f, UiKit.MUTED)
        backupSummary = text("", 13f, UiKit.MUTED)
        addView(actionRow("Synchronisation", "", syncSummary) { openSettings(SETTINGS_SYNC) }, UiKit.matchWidth())
        addView(actionRow("Partage", "", commonValue) { openSharing() }, UiKit.matchWidth(dp(8)))
        addView(actionRow("Import / export", "Contacts en .vcf, agendas en .ics") { openSettings(2) }, UiKit.matchWidth(dp(8)))
        addView(actionRow("Sauvegarde", "", backupSummary) { openSettings(3) }, UiKit.matchWidth(dp(8)))
        addView(actionRow("Aide et diagnostic", "Vérifications et outils de test") { openSettings(4) }, UiKit.matchWidth(dp(8)))
    }

    private fun LinearLayout.addSyncSettings() {
        configSummary = text("", 14f, UiKit.MUTED).apply { setPadding(dp(4), 0, dp(4), dp(8)) }
        addView(configSummary)
        folderValue = text("", 13f, UiKit.MUTED)
        addView(actionRow("Dossier Personnel (tes appareils)", "", folderValue) { chooseFolder() }, UiKit.matchWidth())
        tidyRow = actionRow("Ranger le dossier Personnel", "Renommer en « data » son sous-dossier « PIMSync »") {
            FolderTidy.ask(this@MainActivity, "Personnel") { personalFiles() }
        }.apply { visibility = View.GONE }
        addView(tidyRow, UiKit.matchWidth(dp(8)))
        periodValue = text("", 13f, UiKit.MUTED)
        addView(actionRow("Fréquence de synchronisation", "", periodValue) { chooseSyncPeriod() }, UiKit.matchWidth(dp(8)))
        addView(actionRow("Autoriser en arrière-plan", "Empêche Android de mettre PIMSync en veille") { requestNoBatteryRestriction() }, UiKit.matchWidth(dp(8)))
        addView(card().apply {
            addView(text("Nom de cet appareil", 16f, bold = true))
            deviceId = EditText(context).apply {
                hint = "Identifiant (ex. tel-3f9a2c)"
                setText(DeviceIdentity.current(this@MainActivity, preferences))
                setSingleLine(true)
            }
            addView(deviceId, UiKit.matchWidth(dp(4)))
            addView(secondaryButton("Enregistrer le nom") { saveDeviceId() }, UiKit.matchWidth(dp(8)))
        }, UiKit.matchWidth(dp(8)))
    }

    private fun LinearLayout.addTransfers() {
        addView(sectionTitle("Contacts"))
        addView(actionRow("Importer des contacts", "Un fichier .vcf : sauvegarde ou export d’un autre appareil") { pickVcfToImport() }, UiKit.matchWidth())
        addView(actionRow("Exporter les contacts", "Un fichier .vcf, photos comprises") { exportNow() }, UiKit.matchWidth(dp(8)))
        addView(switchRow("Exporter tous les comptes", "Google, SIM… ou, si désactivé, PIMSync seul",
            ContactExport.allAccounts(this@MainActivity)) { on ->
            preferences.edit().putBoolean(ContactExport.PREFERENCE_ALL_ACCOUNTS, on).apply()
        }, UiKit.matchWidth(dp(8)))
        addView(sectionTitle("Agendas"))
        addView(actionRow("Importer des événements", "Un fichier .ics : invitation, sauvegarde ou export") { pickIcsToImport() }, UiKit.matchWidth())
        addView(actionRow("Exporter les agendas", "Un fichier .ics") { exportIcsNow() }, UiKit.matchWidth(dp(8)))
        addView(switchRow("Exporter tous les agendas", "Google, Samsung… ou, si désactivé, PIMSync seul",
            CalendarExport.allCalendars(this@MainActivity)) { on ->
            preferences.edit().putBoolean(CalendarExport.PREFERENCE_ALL_CALENDARS, on).apply()
        }, UiKit.matchWidth(dp(8)))
    }

    private fun LinearLayout.addDiagnostics() {
        addView(sectionTitle("Boutons de partage"))
        addView(card().apply {
            val steps = UiKit.SHARE_STEPS
            addView(stepLegend(
                steps[0] to "personne d’autre que toi ne le voit.",
                steps[1] to "tes proches le voient, sans la note s’il s’agit d’un contact.",
                steps[2] to "tes proches le voient, et ceux qui ont le mot de passe peuvent le changer.",
                steps[3] to "modifiable, avec la note. Pour les contacts seulement."))
            addView(text("🔒 Agenda avec mot de passe : seuls ceux à qui tu donnes ce mot de passe le voient.", 13f, UiKit.MUTED))
            addView(text("👥 Dans les applis du téléphone : ce que tu partages avec tes proches. À côté du nom pour un agenda, libellé « 👥 Partagé » pour un contact. Ajouter ce libellé à un contact PIMSync le partage en lecture seule, l’enlever arrête le partage, à la synchro suivante.", 13f, UiKit.MUTED))
        }, UiKit.matchWidth())
        addView(secondaryButton("Vérifier si Android autorise l’écriture dans PIMSync") { diagnoseWritableAccount() }, UiKit.matchWidth(dp(4)))
        addView(secondaryButton("Voir comment Android range un contact") { inspectContact() }, UiKit.matchWidth(dp(8)))
        addView(secondaryButton("Créer un contact fictif dans le journal partagé") { createPimSyncTestContact() }, UiKit.matchWidth(dp(8)))
    }

    private fun personalFiles(): SafOperationStore? =
        selectedTree?.let { DocumentFile.fromTreeUri(this, it) }?.let { SafOperationStore(this, it, "") }

    private fun openSharing() {
        if (!isConfigured()) {
            // Le texte d'état peut être hors de l'écran : sans fenêtre, le bouton semble ne rien faire.
            AlertDialog.Builder(this).setTitle("Partage").setMessage("Le partage a besoin du dossier Personnel et des contacts PIMSync. Choisis le dossier, puis « Activer les contacts PIMSync », dans l’onglet Contact.")
                .setPositiveButton("Fermer", null).show()
            return
        }
        startActivity(Intent(this, SharedActivity::class.java))
    }

    private fun openCalendarManager() {
        if (!PimSyncCalendar.ready(this)) { status.text = PimSyncCalendar.notReadyMessage; return }
        startActivity(Intent(this, CalendarManagerActivity::class.java))
    }

    private fun chooseSyncPeriod() {
        val choices = PimSyncSchedule.CHOICES
        AlertDialog.Builder(this)
            .setTitle("Fréquence de synchronisation")
            .setSingleChoiceItems(choices.map { it.first }.toTypedArray(), choices.indexOfFirst { it.second == PimSyncSchedule.periodMinutes(this) }) { dialog, which ->
                PimSyncSchedule.setPeriodMinutes(this, choices[which].second)
                dialog.dismiss()
                refreshHome()
                status.text = if (choices[which].second == PimSyncSchedule.MANUAL)
                    "Synchro manuelle : elle part avec le bouton Synchroniser, ou quand tu modifies un contact ou un événement."
                else "Fréquence enregistrée pour les contacts et les agendas de ce téléphone. Android peut retarder une synchro pour économiser la batterie."
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun scrollFieldIntoView(scroll: ScrollView, field: EditText) {
        if (!field.isShown || scroll.height == 0) return
        val fieldBounds = Rect(0, 0, field.width, field.height)
        scroll.offsetDescendantRectToMyCoords(field, fieldBounds)
        val visibleTop = scroll.paddingTop + 16
        val visibleBottom = scroll.height - scroll.paddingBottom - 24
        when {
            fieldBounds.bottom > visibleBottom ->
                scroll.smoothScrollBy(0, fieldBounds.bottom - visibleBottom)
            fieldBounds.top < visibleTop ->
                scroll.smoothScrollBy(0, fieldBounds.top - visibleTop)
        }
    }

    private fun addGuide(content: LinearLayout) {
        content.addView(TextView(this).apply {
            text = "Parcours guidé — essai sur deux téléphones"
            textSize = 20f
        })
        val storedCode = preferences.getString(KEY_SESSION_CODE, null)
            ?: "essai-${UUID.randomUUID().toString().take(8)}".also {
                preferences.edit().putString(KEY_SESSION_CODE, it).apply()
            }
        sessionCode = EditText(this).apply {
            hint = "Code de session à recopier sur l’autre téléphone"
            setText(storedCode)
            setSingleLine(true)
        }
        content.addView(sessionCode, matchWidth())
        addButton(content, "Enregistrer le code de session") {
            if (saveSessionCode() != null) renderGuide()
        }
        addButton(content, "Créer une nouvelle session (sans effacer les anciens journaux)") {
            sessionCode.setText("essai-${UUID.randomUUID().toString().take(8)}")
            preferences.edit()
                .putInt(KEY_GUIDE_STEP, 0)
                .putString(KEY_GUIDE_RESULTS, "")
                .apply()
            saveSessionCode()
            renderGuide()
        }
        addButton(content, "Test ciblé : nouvel aperçu d’un contact") {
            preferences.edit().putInt(KEY_GUIDE_STEP, GUIDE_CONTACT_PREVIEW_STEP).apply()
            renderGuide()
        }
        addButton(content, "Test ciblé : compte de contacts PIMSync") {
            preferences.edit().putInt(KEY_GUIDE_STEP, GUIDE_NATIVE_ACCOUNT_STEP).apply()
            renderGuide()
        }
        addButton(content, "Refaire les contrôles contacts (comptage et aperçu)") {
            preferences.edit().putInt(KEY_GUIDE_STEP, GUIDE_CONTACTS_STEP).apply()
            renderGuide()
        }
        guideProgress = TextView(this).apply { textSize = 16f }
        guideTitle = TextView(this).apply { textSize = 18f }
        guideInstructions = TextView(this).apply { textSize = 16f }
        guideExpected = TextView(this).apply { textSize = 15f }
        content.addView(guideProgress, matchWidth())
        content.addView(guideTitle, matchWidth())
        content.addView(guideInstructions, matchWidth())
        content.addView(guideExpected, matchWidth())
        addButton(content, "Étape précédente") {
            val next = (preferences.getInt(KEY_GUIDE_STEP, 0) - 1).coerceAtLeast(0)
            preferences.edit().putInt(KEY_GUIDE_STEP, next).apply()
            renderGuide()
        }
        addButton(content, "Étape réussie — continuer") { recordGuideResult(success = true) }
        addButton(content, "Signaler une anomalie") { recordGuideResult(success = false) }
        addButton(content, "Copier mon compte-rendu à coller dans le chat") { copyReport() }
    }

    private data class GuideStep(val title: String, val instructions: String, val expected: String)

    private val guideSteps = listOf(
        GuideStep(
            "0 — Préparer les téléphones",
            "Sur les deux téléphones, choisissez le même dossier local synchronisé par Syncthing-Fork. Donnez-leur des identifiants distincts (telephone-a et telephone-b). Recopiez sur le téléphone B le code de session affiché sur A, puis enregistrez-le sur les deux.",
            "Aucun journal précédent n’est effacé. Le code crée une note de test séparée pour cet essai."
        ),
        GuideStep(
            "1 — Créer la note de départ sur telephone-a",
            "Sur telephone-a, écrivez BASE-<code de session> dans le champ de note, puis touchez Enregistrer cette note de test. Attendez que Syncthing-Fork ait fini la synchronisation.",
            "Le statut doit indiquer une version actuelle contenant BASE-<code>."
        ),
        GuideStep(
            "2 — Lire la note sur telephone-b",
            "Sur telephone-b, touchez Actualiser l’état et les conflits. Ne continuez qu’après la fin de la synchronisation.",
            "B doit afficher la même version BASE-<code> comme actuelle, sans conflit."
        ),
        GuideStep(
            "3 — Modifier hors ligne sur les deux téléphones",
            "Désactivez temporairement la synchronisation Syncthing-Fork sur les deux. Sur A, enregistrez A-<code>. Sur B, enregistrez B-<code>. Ne réactivez pas encore Syncthing.",
            "Les deux textes doivent être différents. Chaque appareil doit avoir écrit son opération pendant qu’il était hors ligne."
        ),
        GuideStep(
            "4 — Vérifier le conflit entre deux modifications",
            "Réactivez Syncthing-Fork sur les deux et attendez la réplication complète. Sur l’un des téléphones, touchez Actualiser l’état et les conflits.",
            "Le statut attendu est CONFLIT avec les deux versions A-<code> et B-<code> conservées. En cas de fichier incomplet, attendez puis actualisez."
        ),
        GuideStep(
            "5 — Résoudre le conflit sur telephone-a",
            "Sur A, saisissez CHOIX-<code> puis touchez Enregistrer cette note de test. Cette nouvelle opération doit être écrite après lecture du conflit.",
            "A doit afficher CHOIX-<code> comme version actuelle, sans conflit."
        ),
        GuideStep(
            "6 — Vérifier la résolution sur telephone-b",
            "Attendez que Syncthing-Fork réplique le choix, puis sur B touchez Actualiser l’état et les conflits.",
            "B doit afficher CHOIX-<code> comme version actuelle, sans conflit."
        ),
        GuideStep(
            "7 — Créer un conflit suppression / modification hors ligne",
            "Désactivez Syncthing-Fork sur les deux téléphones. Sur A, touchez Supprimer la note de test. Sur B, saisissez MODIF-B-<code> puis touchez Enregistrer cette note de test. Réactivez ensuite Syncthing-Fork et attendez la réplication.",
            "La suppression et la modification doivent avoir été faites hors ligne à partir de la même version CHOIX-<code>."
        ),
        GuideStep(
            "8 — Vérifier le conflit suppression / modification",
            "Sur A ou B, touchez Actualiser l’état et les conflits après la fin de la synchronisation.",
            "Le statut attendu est CONFLIT avec une suppression et le texte MODIF-B-<code> tous deux visibles."
        ),
        GuideStep(
            "9 — Contrôle facultatif des contacts en lecture seule",
            "Si tu souhaites tester cette fonction, touche Compter les contacts (lecture seule). Android demandera l’autorisation READ_CONTACTS. Tu peux l’accorder ou la refuser ; aucun contact ne sera copié dans le dossier PIMSync.",
            "Si tu accordes l’autorisation, l’application affiche uniquement le nombre de contacts détectés. Si tu refuses, aucun contact n’est lu et les autres essais continuent normalement."
        ),
        GuideStep(
            "10 — Prévisualiser un contact choisi (lecture seule)",
            "Touche Choisir un contact et afficher l’aperçu. Android peut demander l’autorisation READ_CONTACTS ; choisis ensuite un contact dont tu acceptes d’afficher les coordonnées sur cet écran. Cette étape ne crée aucun fichier et ne transmet pas le contact.",
            "L’aperçu local montre le nom, les téléphones et les adresses e-mail disponibles. Ferme-le après vérification. Aucun détail de contact n’est ajouté au compte-rendu."
        ),
        GuideStep(
            "11 — Synchroniser des contacts d’essai avec le compte PIMSync",
            "Sur les deux téléphones, choisis le dossier partagé, touche Activer le compte de contacts PIMSync et synchroniser, puis accepte READ_CONTACTS et WRITE_CONTACTS. Sur A, touche Créer un contact fictif dans le journal PIMSync. Attends la synchronisation Syncthing. Sur B, retouche Activer le compte de contacts PIMSync et synchroniser pour relire le journal, puis vérifie dans Contacts que la fiche apparaît sous PIMSync. Pour vérifier le retour Android vers PIMSync, crée ensuite une fiche fictive directement dans Contacts en choisissant PIMSync comme destination, puis vérifie sa réplication sur l’autre téléphone.",
            "Les contacts créés dans les comptes Google, SIM ou appareil restent inchangés. Les deux fiches d’essai uniquement doivent être visibles sous le compte PIMSync sur les deux téléphones."
        ),
        GuideStep(
            "12 — Envoyer les résultats",
            "Sur chaque téléphone, touchez Copier mon compte-rendu à coller dans le chat. Revenez dans cette conversation et collez les deux comptes-rendus. Vous pouvez ajouter un commentaire dans le champ prévu plus bas.",
            "Le compte-rendu inclut la version de l’application, le code de session, l’identifiant de l’appareil, l’état courant et les étapes validées ou signalées."
        )
    )

    private fun saveSessionCode(): String? {
        val code = sessionCode.text.toString().trim()
        if (!code.matches(Regex("[A-Za-z0-9_-]{1,32}"))) {
            status.text = "Code invalide : utilisez 1 à 32 lettres, chiffres, tirets ou tirets bas."
            return null
        }
        val previous = preferences.getString(KEY_SESSION_CODE, null)
        if (previous != null && previous != code) {
            preferences.edit().putInt(KEY_GUIDE_STEP, 0).putString(KEY_GUIDE_RESULTS, "").apply()
        }
        preferences.edit().putString(KEY_SESSION_CODE, code).apply()
        return code
    }

    private fun sessionObjectId(): String? = saveSessionCode()?.let { "guided-$it" }

    private fun renderGuide() {
        if (!::guideProgress.isInitialized) return
        val stepIndex = preferences.getInt(KEY_GUIDE_STEP, 0).coerceIn(0, guideSteps.lastIndex)
        val step = guideSteps[stepIndex]
        val code = preferences.getString(KEY_SESSION_CODE, sessionCode.text.toString())
        guideProgress.text = "Étape ${stepIndex + 1} sur ${guideSteps.size}  •  Session : $code"
        guideTitle.text = step.title
        guideInstructions.text = step.instructions.replace("<code>", code.orEmpty())
        guideExpected.text = "Résultat attendu : ${step.expected.replace("<code>", code.orEmpty())}"
    }

    private fun recordGuideResult(success: Boolean) {
        val code = saveSessionCode() ?: return
        val index = preferences.getInt(KEY_GUIDE_STEP, 0).coerceIn(0, guideSteps.lastIndex)
        val comment = resultComment.text.toString().trim()
        val line = "Version ${BuildConfig.VERSION_NAME} — étape ${index + 1} (${guideSteps[index].title}) : ${if (success) "RÉUSSIE" else "ANOMALIE"}" +
            if (comment.isNotEmpty()) " — $comment" else ""
        val old = preferences.getString(KEY_GUIDE_RESULTS, "").orEmpty()
        preferences.edit()
            .putString(KEY_GUIDE_RESULTS, listOf(old, "Session $code / appareil ${DeviceIdentity.current(this@MainActivity, preferences)}", line)
                .filter { it.isNotBlank() }.joinToString("\n"))
            .putInt(KEY_GUIDE_STEP, if (success) (index + 1).coerceAtMost(guideSteps.lastIndex) else index)
            .apply()
        resultComment.text.clear()
        status.text = if (success) "Étape ${index + 1} notée comme réussie." else "Anomalie notée. L’étape reste affichée pour permettre de refaire la vérification."
        renderGuide()
    }

    private fun copyReport() {
        val id = saveDeviceId() ?: return
        val objectId = sessionObjectId() ?: return
        val root = selectedRoot() ?: return
        status.text = "Préparation du compte-rendu…"
        Busy.thread("pimsync-test-report", "Préparation du compte-rendu…") {
            val report = try {
                val inspection = PimSyncEngine(SafOperationStore(this, root, id), id).inspect(objectId)
                buildString {
                    appendLine("PIMSync — compte-rendu de test")
                    appendLine("Application : ${BuildConfig.VERSION_NAME}")
                    appendLine("Session : ${preferences.getString(KEY_SESSION_CODE, "?")}")
                    appendLine("Appareil : $id")
                    appendLine("État actuel : ${describe(inspection)}")
                    append("Étapes notées :\n")
                    append(preferences.getString(KEY_GUIDE_RESULTS, "Aucune étape notée.").orEmpty().ifBlank { "Aucune étape notée." })
                }
            } catch (e: Exception) {
                "Impossible de préparer le compte-rendu : ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread {
                if (report.startsWith("Impossible de préparer")) {
                    status.text = report
                } else {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Compte-rendu PIMSync", report))
                    status.text = "Compte-rendu copié. Revenez dans le chat et collez-le.\n\n$report"
                }
            }
        }
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        }, matchWidth())
    }

    private fun saveDeviceId(): String? {
        val value = deviceId.text.toString().trim()
        if (!value.matches(Regex("[A-Za-z0-9_-]{1,48}"))) {
            status.text = "Identifiant invalide : utilisez 1 à 48 lettres, chiffres, tirets ou tirets bas."
            return null
        }
        preferences.edit().putString("device_id", value).apply()
        status.text = "Identifiant enregistré : $value"
        return value
    }

    private fun chooseFolder() {
        FolderTidy.explain(this, "Personnel", "Ce dossier est pour tes propres appareils : choisis-le dans ton partage Syncthing, le même sur chacun.") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            selectedTree?.let { intent.putExtra("android.provider.extra.INITIAL_URI", it) }
            startActivityForResult(intent, REQUEST_TREE)
        }
    }

    private fun inspectContactsReadOnly() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingContactPreview = false
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_READ_CONTACTS)
            return
        }
        status.text = "Comptage des contacts en lecture seule…"
        Busy.thread("pimsync-read-only-contacts", "Lecture des contacts…") {
            val result = try {
                val count = contentResolver.query(
                    ContactsContract.Contacts.CONTENT_URI,
                    arrayOf(ContactsContract.Contacts._ID),
                    null,
                    null,
                    null
                )?.use { it.count } ?: error("Le fournisseur Contacts n’a pas répondu")
                "Lecture seule réussie : $count contacts détectés. Aucun contenu n’a été copié, modifié ou synchronisé."
            } catch (e: Exception) {
                "Lecture des contacts impossible : ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { status.text = result }
        }
    }

    private fun chooseContactForReadOnlyPreview() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingContactPreview = true
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_READ_CONTACTS)
            return
        }
        launchContactPicker()
    }

    private fun enablePimSyncAccount() {
        if (selectedRoot() == null) return
        AlertDialog.Builder(this)
            .setTitle("Activer les contacts PIMSync ?")
            .setMessage("Android demande l’autorisation de lire et modifier Contacts pour fournir le compte PIMSync. Toutes les fiches du compte PIMSync sont partagées avec les autres téléphones du dossier. Les comptes Google, SIM et appareil ne sont ni parcourus ni modifiés, sauf si tu copies ou déplaces toi-même des contacts vers PIMSync.")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Continuer") { _, _ ->
                val permissions = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
                if (permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
                    requestPermissions(permissions, REQUEST_CONTACT_ACCOUNT)
                } else {
                    configurePimSyncAccount()
                }
            }
            .show()
    }

    private fun configurePimSyncAccount() {
        val id = saveDeviceId() ?: return
        if (selectedRoot() == null) return
        try {
            val account = PimSyncAccount.account()
            AccountManager.get(this).addAccountExplicitly(account, null, null)
            ContentResolver.setIsSyncable(account, PimSyncAccount.AUTHORITY, 1)
            ContentResolver.setSyncAutomatically(account, PimSyncAccount.AUTHORITY, true)
            preferences.edit().putBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, true).apply()
            PimSyncSchedule.applyPeriod(this)
            PimSyncSchedule.requestNow()
            refreshHome()
            status.text = "Compte PIMSync activé sur $id. Demande de synchronisation envoyée ; consulte le résultat du dernier sync après quelques secondes."
        } catch (e: Exception) {
            status.text = "Activation du compte Contacts PIMSync impossible : ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun syncNow() {
        if (!preferences.getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) {
            status.text = "Active d’abord les contacts PIMSync dans l’onglet Contact."
            return
        }
        PimSyncSchedule.requestNow()
        PimSyncSchedule.requestCalendarNow(this)
        status.text = "Synchronisation demandée. L’état se met à jour tout seul dans quelques secondes."
    }

    private fun enableCalendar() {
        if (selectedRoot() == null) return
        val permissions = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        if (permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(permissions, REQUEST_CALENDAR)
        } else {
            configureCalendar()
        }
    }

    private fun configureCalendar() {
        val id = saveDeviceId() ?: return
        if (selectedRoot() == null) return
        status.text = "Activation de l’agenda PIMSync…"
        Busy.thread("pimsync-calendar-enable", "Activation de l’agenda…") {
            val message = runCatching {
                val account = PimSyncAccount.account()
                AccountManager.get(this).addAccountExplicitly(account, null, null)
                PimSyncCalendar.ensureCalendar(this, account)
                ContentResolver.setIsSyncable(account, android.provider.CalendarContract.AUTHORITY, 1)
                ContentResolver.setSyncAutomatically(account, android.provider.CalendarContract.AUTHORITY, true)
                preferences.edit().putBoolean(PimSyncCalendar.PREFERENCE_ENABLED, true).apply()
                PimSyncSchedule.applyPeriod(this)
                PimSyncCalendar.requestSync()
                "Agenda PIMSync activé sur $id. Le calendrier « PIMSync » apparaît dans ton appli Agenda (pense à le cocher s’il est masqué)."
            }.getOrElse { "Activation de l’agenda impossible : ${it.message ?: it.javaClass.simpleName}" }
            runOnUiThread { status.text = message; refreshHome() }
        }
    }

    private fun openNewEvent() {
        if (!PimSyncCalendar.ready(this)) { status.text = PimSyncCalendar.notReadyMessage; return }
        try {
            startActivity(Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI).apply {
                PimSyncCalendar.findCalendar(this@MainActivity)?.let { putExtra(android.provider.CalendarContract.Events.CALENDAR_ID, it) }
            })
        } catch (_: Exception) {
            status.text = "Aucune appli Agenda n’est installée."
        }
    }

    private fun pickIcsToImport() {
        if (!PimSyncCalendar.ready(this)) { status.text = PimSyncCalendar.notReadyMessage; return }
        startActivityForResult(CalendarImport.pickerIntent(), REQUEST_IMPORT_ICS)
    }

    private fun exportIcsNow() {
        if (!PimSyncCalendar.hasPermissions(this)) { status.text = PimSyncCalendar.notReadyMessage; return }
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(Date())
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/calendar"
            putExtra(Intent.EXTRA_TITLE, "PIMSync-agenda-$day.ics")
        }, REQUEST_EXPORT_ICS)
    }

    private fun exportIcsToFile(uri: Uri) {
        status.text = "Export .ics en cours…"
        Busy.thread("pimsync-ics-export", "Export en cours…") {
            val message = runCatching { CalendarExport.exportTo(this, uri) }
                .getOrElse { "Export impossible : ${it.message ?: it.javaClass.simpleName}" }
            runOnUiThread { status.text = message; refreshHome() }
        }
    }

    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (preferences.getBoolean("notification_permission_asked", false)) return
        preferences.edit().putBoolean("notification_permission_asked", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    private fun showContactsSyncResult() {
        val result = preferences.getString(PimSyncAccount.PREFERENCE_LAST_CONTACTS_SYNC_RESULT, null)
        val time = preferences.getLong(PimSyncAccount.PREFERENCE_LAST_CONTACTS_SYNC_TIME, 0L)
        status.text = if (result == null || time == 0L) {
            "Aucun résultat de synchronisation Contacts enregistré sur cet appareil. Active le compte et réessaie après quelques secondes."
        } else {
            "Dernier sync Contacts (${DateFormat.getDateTimeInstance().format(Date(time))}) : $result"
        }
    }

    private fun inspectContact() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            status.text = "Autorise d’abord l’accès aux contacts."
            return
        }
        try {
            startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI), REQUEST_INSPECT_CONTACT)
        } catch (_: android.content.ActivityNotFoundException) {
            status.text = "Aucune application Contacts ne permet de choisir un contact."
        }
    }

    private fun showContactContent(uri: Uri) = Busy.thread("pimsync-inspect", "Lecture du contact…") {
        val text = runCatching { ContactInspector.describe(this, uri) }.getOrElse { "Lecture impossible : ${it.message ?: it.javaClass.simpleName}" }
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            AlertDialog.Builder(this).setTitle("Contenu du contact").setMessage("Aucune valeur n’est affichée, seulement leur nature.\n\n$text")
                .setPositiveButton("Fermer", null)
                .setNeutralButton("Copier") { _, _ ->
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Contenu du contact", text))
                }.show()
        }
    }

    private fun diagnoseWritableAccount() {
        try {
            val account = PimSyncAccount.account()
            val authenticator = AccountManager.get(this).authenticatorTypes
                .any { it.type == PimSyncAccount.ACCOUNT_TYPE }
            val registeredAccount = AccountManager.get(this).getAccountsByType(PimSyncAccount.ACCOUNT_TYPE)
                .any { it.name == account.name }
            val adapter = ContentResolver.getSyncAdapterTypes().firstOrNull {
                it.accountType == PimSyncAccount.ACCOUNT_TYPE && it.authority == PimSyncAccount.AUTHORITY
            }
            val syncable = ContentResolver.getIsSyncable(account, PimSyncAccount.AUTHORITY)
            val canRead = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            val canWrite = checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
            status.text = buildString {
                appendLine("Diagnostic du compte Contacts PIMSync")
                appendLine("Compte Android présent : ${if (registeredAccount) "oui" else "non"}")
                appendLine("Authentificateur déclaré : ${if (authenticator) "oui" else "non"}")
                appendLine("Adaptateur Contacts déclaré : ${if (adapter != null) "oui" else "non"}")
                appendLine("Android le propose pour l’écriture : ${if (adapter?.supportsUploading() == true) "oui" else "non"}")
                appendLine("Compte synchronisable : $syncable")
                appendLine("Compte visible dans les réglages : ${adapter?.isUserVisible() == true}")
                appendLine("Autorisations Contacts : lecture ${if (canRead) "oui" else "non"}, écriture ${if (canWrite) "oui" else "non"}")
                if (adapter == null || !adapter.supportsUploading() || syncable <= 0) {
                    append("Android ne déclare pas actuellement ce compte comme destination d’écriture.")
                } else {
                    append("Android déclare le compte inscriptible. Si Contacts ne le propose pas, le sélecteur de cette application masque ou filtre les comptes tiers.")
                }
            }
        } catch (error: Exception) {
            status.text = "Diagnostic impossible sans fermer PIMSync : ${error.message ?: error.javaClass.simpleName}"
        }
    }

    private fun openPimSyncContactEditor() {
        val account = PimSyncAccount.account()
        val exists = AccountManager.get(this).getAccountsByType(PimSyncAccount.ACCOUNT_TYPE)
            .any { it.name == account.name }
        if (!exists) {
            status.text = "Compte PIMSync absent. Active-le d’abord dans l’onglet Contact."
            return
        }
        try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                setType(ContactsContract.Contacts.CONTENT_TYPE)
                putExtra(ContactsContract.Intents.Insert.EXTRA_ACCOUNT, account)
            }
            startActivity(intent)
        } catch (error: Exception) {
            status.text = "Impossible d’ouvrir Contacts avec PIMSync présélectionné : ${error.message ?: error.javaClass.simpleName}"
        }
    }

    private fun createPimSyncTestContact() {
        val id = saveDeviceId() ?: return
        val root = selectedRoot() ?: return
        val token = UUID.randomUUID().toString().take(8)
        val objectId = "${PimSyncObjects.CONTACT_PREFIX}${UUID.randomUUID()}"
        val card = PimContactCard(
            displayName = "PIMSync Test $id $token",
            phones = listOf("00000000"),
            emails = listOf("pimsync-test-$token@example.invalid")
        )
        status.text = "Création du contact fictif dans le journal PIMSync…"
        Busy.thread("pimsync-test-contact", "Création du contact…") {
            val message = try {
                val engine = PimSyncEngine(SafOperationStore(this, root, id), id)
                val operation = JournalLock.write { engine.upsert(objectId, VCardCodec.encode(card)) }
                if (preferences.getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)) {
                    ContentResolver.requestSync(PimSyncAccount.account(), PimSyncAccount.AUTHORITY, Bundle().apply {
                        putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                        putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
                    })
                }
                "Contact fictif écrit dans PIMSync (${operation.operationId}). Active le compte Contacts PIMSync si ce n’est pas déjà fait, puis attends la synchronisation Android et Syncthing."
            } catch (e: Exception) {
                "Création du contact fictif impossible : ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { status.text = message }
        }
    }

    private fun launchContactPicker() {
        pendingContactPreview = false
        try {
            startActivityForResult(
                Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI),
                REQUEST_PICK_CONTACT
            )
        } catch (e: Exception) {
            status.text = "Impossible d’ouvrir le sélecteur de contacts : ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun previewSelectedContact(contactUri: Uri) {
        readSelectedContact(contactUri) { name, phones, emails ->
            val preview = buildString {
                appendLine("Nom : ${name.ifBlank { "(non renseigné)" }}")
                appendLine("Téléphones : ${phones.size}")
                phones.forEach { appendLine("• $it") }
                appendLine("Adresses e-mail : ${emails.size}")
                emails.forEach { appendLine("• $it") }
                appendLine()
                append("Aucune donnée n’a été enregistrée ou synchronisée.")
            }
            AlertDialog.Builder(this)
                .setTitle("Aperçu local — lecture seule")
                .setMessage(preview)
                .setPositiveButton("Fermer", null)
                .show()
            status.text = "Aperçu fermé. Aucune donnée de contact n’a été enregistrée."
        }
    }

    private fun readSelectedContact(
        contactUri: Uri,
        onRead: (name: String, phones: List<String>, emails: List<String>) -> Unit
    ) {
        val contactId = contactUri.lastPathSegment ?: run {
            status.text = "Le sélecteur n’a pas fourni d’identifiant de contact."
            return
        }
        status.text = "Lecture locale du contact sélectionné…"
        Busy.thread("pimsync-contact-preview", "Lecture du contact…") {
            val preview = try {
                val name = contentResolver.query(
                    contactUri,
                    arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }.orEmpty()
                val phones = readContactValues(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    contactId
                )
                val emails = readContactValues(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                    contactId
                )
                PimContactCard(name, phones, emails)
            } catch (e: Exception) {
                e
            }
            runOnUiThread {
                if (preview is PimContactCard) onRead(preview.displayName, preview.phones, preview.emails)
                else status.text = "Lecture impossible : ${(preview as Exception).message ?: preview.javaClass.simpleName}"
            }
        }
    }

    private fun showSharedContacts() {
        val id = saveDeviceId() ?: return
        val root = selectedRoot() ?: return
        status.text = "Lecture des contacts du journal partagé…"
        Busy.thread("pimsync-shared-contacts", "Lecture du journal…") {
            val result = try {
                val engine = PimSyncEngine(SafOperationStore(this, root, id), id)
                val entries = engine.inspectAll()
                    .filter { it.objectId.startsWith("contact-") }
                    .mapNotNull { inspection ->
                        when (val state = inspection.state) {
                            is ObjectState.Current -> {
                                val card = VCardCodec.decode(state.operation.payload.orEmpty())
                                val title = card.displayName.ifBlank { "Contact sans nom" }
                                val details = buildString {
                                    appendLine("Nom : $title")
                                    appendLine("Téléphones : ${card.phones.size}")
                                    card.phones.forEach { appendLine("• $it") }
                                    appendLine("Adresses e-mail : ${card.emails.size}")
                                    card.emails.forEach { appendLine("• $it") }
                                    append("\nCette fiche est lue depuis le journal PIMSync. Le carnet Android n’a pas été modifié.")
                                }
                                title to details
                            }
                            is ObjectState.Conflict -> "Conflit" to "Cette fiche a ${state.concurrentOperations.size} versions concurrentes."
                            is ObjectState.Deleted -> null
                            ObjectState.Missing -> null
                        }
                    }
                entries
            } catch (e: Exception) {
                e
            }
            runOnUiThread {
                if (result is Exception) {
                    status.text = "Lecture des contacts impossible : ${result.message ?: result.javaClass.simpleName}"
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val entries = result as List<Pair<String, String>>
                    if (entries.isEmpty()) {
                        status.text = "Aucun contact actif trouvé dans le journal PIMSync."
                    } else {
                        status.text = "${entries.size} contact(s) trouvé(s) dans le journal PIMSync."
                        AlertDialog.Builder(this)
                            .setTitle("Contacts PIMSync — toucher pour lire la fiche")
                            .setItems(entries.map { it.first }.toTypedArray()) { _, which ->
                                val (name, details) = entries[which]
                                AlertDialog.Builder(this).setTitle(name).setMessage(details)
                                    .setPositiveButton("Fermer", null).show()
                            }
                            .setNegativeButton("Fermer", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun readContactValues(uri: Uri, column: String, idColumn: String, contactId: String): List<String> =
        contentResolver.query(uri, arrayOf(column), "$idColumn = ?", arrayOf(contactId), null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) cursor.getString(0)?.takeIf { it.isNotBlank() }?.let(::add)
            }
        } ?: emptyList()

    @Deprecated("The result is used to continue the user-requested read-only contacts check")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CALENDAR) {
            if (grantResults.size == 2 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) configureCalendar()
            else status.text = "Agenda PIMSync non activé : les deux autorisations Agenda sont nécessaires."
            return
        }
        if (requestCode == REQUEST_CONTACT_ACCOUNT) {
            if (grantResults.size == 2 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                configurePimSyncAccount()
            } else {
                status.text = "Compte PIMSync non activé : les deux autorisations Contacts sont nécessaires. Aucun contact n’a été modifié."
            }
            return
        }
        if (requestCode != REQUEST_READ_CONTACTS) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (pendingContactPreview) launchContactPicker() else inspectContactsReadOnly()
        } else {
            pendingContactPreview = false
            status.text = "Autorisation refusée. Aucun contact n’a été lu. Tu peux continuer les autres essais."
        }
    }

    @Deprecated("The result is used to persist the SAF directory permission")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK_CONTACT) {
            if (resultCode == RESULT_OK) data?.data?.let(::previewSelectedContact)
            return
        }
        if (backupUi.onActivityResult(requestCode, resultCode == RESULT_OK, data?.data)) return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_INSPECT_CONTACT -> { data?.data?.let(::showContactContent); return }
            REQUEST_IMPORT_VCF -> { data?.data?.let { ContactImport.forwardVcf(this, it) }; return }
            REQUEST_EXPORT_FILE -> { data?.data?.let(::exportToFile); return }
            REQUEST_IMPORT_ICS -> { data?.data?.let { CalendarImport.forwardIcs(this, it) }; return }
            REQUEST_EXPORT_ICS -> { data?.data?.let(::exportIcsToFile); return }
        }
        if (requestCode != REQUEST_TREE) return
        val uri = data?.data ?: return
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (CommonFolder.tree(this)?.let { CommonFolder.overlaps(it, uri) } == true) {
            status.text = "Ce dossier touche à ton dossier Commun, partagé avec tes proches. Choisis un dossier à part pour Personnel."
            return
        }
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
            val root = DocumentFile.fromTreeUri(this, uri)
            if (root != null && SafOperationStore(this, root, "").holdsOtherKind()) {
                status.text = "Ce dossier est un dossier Commun, partagé avec des proches. Choisis un dossier à part pour Personnel."
                return
            }
            FolderTidy.confirmIfBusy(this, root?.let { SafOperationStore(this, it, "") }, ::chooseFolder) {
                selectedTree = uri
                updateStatus("Dossier Personnel choisi.")
            }
        } catch (e: Exception) {
            status.text = "Impossible de conserver l’autorisation : ${e.message}"
        }
    }

    private fun exportToFile(uri: Uri) {
        status.text = "Export en cours…"
        Busy.thread("pimsync-export", "Export en cours…") {
            val message = runCatching { ContactExport.exportTo(this, uri) }
                .getOrElse { "Export impossible : ${it.message ?: it.javaClass.simpleName}" }
            runOnUiThread { status.text = message; refreshHome() }
        }
    }

    private fun selectedRoot(): DocumentFile? {
        val uri = selectedTree ?: run {
            status.text = "Choisissez d’abord le dossier PIMSync existant."
            return null
        }
        return DocumentFile.fromTreeUri(this, uri)?.takeIf { it.canRead() && it.canWrite() }
            ?: run {
                status.text = "Le dossier n’est pas accessible en lecture et écriture. Vérifiez l’autorisation SAF."
                null
            }
    }

    private fun ensureDirectory(parent: DocumentFile, name: String): DocumentFile {
        val existing = parent.findFile(name)
        if (existing != null) {
            check(existing.isDirectory) { "'$name' existe mais n’est pas un dossier" }
            return existing
        }
        return parent.createDirectory(name)
            ?: error("Impossible de créer le dossier '$name' via SAF")
    }

    private fun runFileTest() {
        val id = saveDeviceId() ?: return
        try {
            val root = selectedRoot() ?: return
            val tests = ensureDirectory(ensureDirectory(root, "data"), "prototype-tests")
            val perDevice = ensureDirectory(tests, id)
            val name = "saf-test-${UUID.randomUUID()}.txt"
            val file = perDevice.createFile("text/plain", name) ?: error("Création refusée par le fournisseur SAF")
            writeText(file, "première version")
            check(readText(file) == "première version") { "Lecture du premier contenu incorrecte" }
            writeText(file, "contenu modifié")
            check(readText(file) == "contenu modifié") { "Modification ou relecture incorrecte" }
            val renamed = file.renameTo("$name.renamed")
            val current = if (renamed) perDevice.findFile("$name.renamed") ?: file else file
            val deleted = current.delete()
            status.text = buildString {
                appendLine("Création, lecture et modification : réussies.")
                appendLine("Renommage : ${if (renamed) "accepté" else "refusé par le fournisseur SAF"}.")
                append("Suppression : ${if (deleted) "réussie" else "refusée (fichier de test conservé)"}.")
            }
        } catch (e: Exception) {
            status.text = "Échec du test SAF : ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun writeDemoNote() {
        val payload = demoNoteText.text.toString()
        if (payload.isBlank()) {
            status.text = "Saisissez d’abord un texte de démonstration."
            return
        }
        val objectId = sessionObjectId() ?: return
        runEngineAction { engine ->
            val operation = engine.upsert(objectId, payload)
            "Note enregistrée dans l’opération ${operation.operationId}.\n${describe(engine.inspect(objectId))}"
        }
    }

    private fun deleteDemoNote() {
        val objectId = sessionObjectId() ?: return
        runEngineAction { engine ->
            val operation = engine.delete(objectId)
            "Marqueur de suppression écrit (${operation.operationId}).\n${describe(engine.inspect(objectId))}"
        }
    }

    private fun refreshDemoNote() {
        val objectId = sessionObjectId() ?: return
        runEngineAction { engine -> describe(engine.inspect(objectId)) }
    }

    private fun runEngineAction(action: (PimSyncEngine) -> String) {
        val id = saveDeviceId() ?: return
        val root = selectedRoot() ?: return
        status.text = "Lecture du journal PIMSync…"
        Busy.thread("pimsync-demo-engine", "Lecture du journal…") {
            val message = try {
                val store = SafOperationStore(this, root, id)
                JournalLock.write { action(PimSyncEngine(store, id)) }
            } catch (e: Exception) {
                "Échec du moteur : ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { status.text = message }
        }
    }

    private fun describe(inspection: ObjectInspection): String = buildString {
        when (val state = inspection.state) {
            ObjectState.Missing -> append("Aucune note de test n’a encore été enregistrée.")
            is ObjectState.Current -> append("Une version actuelle (${state.operation.deviceId}) : ${state.operation.payload}")
            is ObjectState.Deleted -> append("La note est supprimée. Son marqueur reste dans le journal (${state.tombstone.deviceId}).")
            is ObjectState.Conflict -> {
                appendLine("CONFLIT : ${state.concurrentOperations.size} versions concurrentes sont conservées.")
                state.concurrentOperations.forEach { operation ->
                    val value = if (operation.kind.name == "DELETE") "suppression" else operation.payload
                    appendLine("• ${operation.deviceId} : $value")
                }
                if (state.concurrentOperations.isNotEmpty()) setLength(length - 1)
            }
        }
        if (inspection.invalidRecords.isNotEmpty()) {
            appendLine()
            append("Fichiers incomplets/illisibles : ${inspection.invalidRecords.size}. Attendez la fin de la réplication puis actualisez.")
        }
        if (inspection.ignoredRecords.isNotEmpty()) {
            appendLine()
            append("Anciens fichiers de test ignorés : ${inspection.ignoredRecords.size}.")
        }
    }

    private fun writeText(file: DocumentFile, value: String) {
        contentResolver.openOutputStream(file.uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(value) }
            ?: error("Ouverture en écriture refusée")
    }

    private fun readText(file: DocumentFile): String =
        contentResolver.openInputStream(file.uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("Ouverture en lecture refusée")

    private fun updateStatus(prefix: String? = null) {
        if (prefix != null) status.text = prefix
        refreshHome()
    }

    /** Compte présent et autorisé : sinon l'onglet Contact propose de l'activer, aussi après un retrait dans Android. */
    private fun contactsActive(): Boolean = isConfigured() && ContactImport.ready(this) &&
        AccountManager.get(this).getAccountsByType(PimSyncAccount.ACCOUNT_TYPE).any { it.name == PimSyncAccount.ACCOUNT_NAME }

    private fun isConfigured(): Boolean =
        selectedTree != null && preferences.getBoolean(PimSyncAccount.PREFERENCE_ACCOUNT_ENABLED, false)

    private fun refreshHome() {
        if (!::configSummary.isInitialized) return
        val configured = contactsActive()
        val lastTime = preferences.getLong(PimSyncAccount.PREFERENCE_LAST_CONTACTS_SYNC_TIME, 0L)
        val result = preferences.getString(PimSyncAccount.PREFERENCE_LAST_CONTACTS_SYNC_RESULT, null)
        val ok = preferences.getBoolean(PimSyncAccount.PREFERENCE_LAST_SYNC_OK, result?.startsWith("Réussite") == true)
        val calendarConflicts = preferences.getInt(PimSyncCalendar.PREFERENCE_CONFLICT_COUNT, 0)
        // Onglet Contact : ceux de l'agenda sont comptés dans l'onglet Agenda.
        val conflicts = preferences.getInt(PimSyncAccount.PREFERENCE_CONFLICT_COUNT, 0)
        val (title, color) = when {
            selectedTree == null -> "Dossier à choisir" to UiKit.MUTED
            !configured -> "Contacts non activés" to UiKit.MUTED
            lastTime == 0L -> "Pas encore synchronisé" to UiKit.MUTED
            !ok -> "Dernier sync en échec" to UiKit.WARN
            else -> "Synchronisé" to UiKit.OK
        }
        homeTitle.text = title
        homeDot.background = rounded(color, 6)
        homeTime.text = if (lastTime == 0L) "" else relativeTime(lastTime)
        contactCountView.text = if (preferences.contains(PimSyncAccount.PREFERENCE_CONTACT_COUNT))
            preferences.getInt(PimSyncAccount.PREFERENCE_CONTACT_COUNT, 0).toString() else "–"
        conflictCountView.text = if (lastTime == 0L) "–" else conflicts.toString()
        homeAction.text = when {
            selectedTree == null -> "Choisir le dossier Personnel"
            configured -> "Synchroniser maintenant"
            else -> "Activer les contacts PIMSync"
        }
        showAuto(homeAuto, PimSyncAccount.AUTHORITY, configured)
        conflictBanner.visibility = if (configured && conflicts > 0) View.VISIBLE else View.GONE
        conflictBannerText.text = if (conflicts > 1) "$conflicts conflits à régler" else "1 conflit à régler"

        journalText.text = if (result == null || lastTime == 0L) {
            "Aucune synchronisation enregistrée sur cet appareil."
        } else {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(lastTime)) + "\n\n" + result
        }
        val exportTime = preferences.getLong(ContactExport.PREFERENCE_LAST_TIME, 0L)
        exportJournalText.text = if (exportTime == 0L) "Aucun export pour l’instant." else
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(exportTime)) + "\n" +
                preferences.getString(ContactExport.PREFERENCE_LAST_RESULT, "").orEmpty()

        refreshAgenda(calendarConflicts)

        configSummary.text = if (!configured)
            "À faire une seule fois : choisis le dossier Personnel, puis active les contacts et l’agenda dans leurs onglets."
        else "Ces réglages valent pour les contacts et les agendas de ce téléphone."
        commonValue.text = CommonFolder.tree(this)?.let { "Avec tes proches, dossier Commun : " + UiKit.folderName(it) } ?: "Contacts et agendas avec tes proches, pas encore configuré"
        folderValue.text = selectedTree?.let(UiKit::folderName) ?: "À choisir"
        FolderTidy.refresh(this, tidyRow) { personalFiles() }
        val period = PimSyncSchedule.periodMinutes(this)
        periodValue.text = PimSyncSchedule.CHOICES.firstOrNull { it.second == period }?.first ?: "Toutes les $period minutes"
        syncSummary.text = if (selectedTree == null) "Dossier Personnel à choisir" else "${folderValue.text} · ${periodValue.text}"
        backupUi.refresh()
        backupSummary.text = backupUi.summary()
        backupJournalText.text = backupUi.lastResult()
    }

    private fun refreshAgenda(conflicts: Int) {
        val enabled = PimSyncCalendar.ready(this)
        val time = preferences.getLong(PimSyncCalendar.PREFERENCE_LAST_TIME, 0L)
        val result = preferences.getString(PimSyncCalendar.PREFERENCE_LAST_RESULT, null)
        val ok = preferences.getBoolean(PimSyncCalendar.PREFERENCE_LAST_OK, false)
        val (title, color) = when {
            !enabled -> "Agenda non activé" to UiKit.MUTED
            time == 0L -> "Pas encore synchronisé" to UiKit.MUTED
            !ok -> "Dernier sync en échec" to UiKit.WARN
            else -> "Synchronisé" to UiKit.OK
        }
        agendaTitle.text = title
        agendaDot.background = rounded(color, 6)
        agendaTime.text = if (time == 0L) "" else relativeTime(time)
        eventCountView.text = if (preferences.contains(PimSyncCalendar.PREFERENCE_EVENT_COUNT))
            preferences.getInt(PimSyncCalendar.PREFERENCE_EVENT_COUNT, 0).toString() else "–"
        agendaConflictView.text = if (time == 0L) "–" else conflicts.toString()
        agendaAction.text = when {
            selectedTree == null -> "Choisir le dossier Personnel"
            enabled -> "Synchroniser l’agenda"
            else -> "Activer l’agenda PIMSync"
        }
        showAuto(agendaAuto, android.provider.CalendarContract.AUTHORITY, enabled)
        agendaConflictRow.visibility = if (enabled && conflicts > 0) View.VISIBLE else View.GONE
        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        agendaJournalText.text = if (result == null || time == 0L) "Aucune synchronisation de l’agenda sur cet appareil."
            else format.format(Date(time)) + "\n\n" + result
        val exportTime = preferences.getLong(CalendarExport.PREFERENCE_LAST_TIME, 0L)
        icsExportJournalText.text = if (exportTime == 0L) "Aucun export pour l’instant." else
            format.format(Date(exportTime)) + "\n" + preferences.getString(CalendarExport.PREFERENCE_LAST_RESULT, "").orEmpty()
    }

    private fun relativeTime(millis: Long): String {
        val minutes = (System.currentTimeMillis() - millis) / 60_000L
        return when {
            minutes < 1 -> "à l’instant"
            minutes < 60 -> "il y a $minutes min"
            minutes < 24 * 60 -> "il y a ${minutes / 60} h"
            else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(millis))
        }
    }

    private fun pickVcfToImport() {
        if (!ContactImport.ready(this)) {
            status.text = ContactImport.notReadyMessage
            return
        }
        startActivityForResult(ContactImport.vcfPickerIntent(), REQUEST_IMPORT_VCF)
    }

    private fun exportNow() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED || !isConfigured()) {
            status.text = "Active d’abord les contacts PIMSync (onglet Contact)."
            return
        }
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(Date())
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/x-vcard"
            putExtra(Intent.EXTRA_TITLE, "PIMSync-contacts-$day.vcf")
        }, REQUEST_EXPORT_FILE)
    }

    override fun onResume() {
        super.onResume()
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        everyMinute.run()
    }

    override fun onPause() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        window.decorView.removeCallbacks(everyMinute)
        super.onPause()
    }

    private fun requestNoBatteryRestriction() {
        if (Build.VERSION.SDK_INT < 23) return
        val power = getSystemService(PowerManager::class.java)
        if (power?.isIgnoringBatteryOptimizations(packageName) == true) {
            status.text = "PIMSync est déjà exempté de l’optimisation de batterie. Sur Samsung, vérifie aussi qu’il n’est pas dans « Applis en veille »."
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    companion object {
        private const val REQUEST_TREE = 42
        private const val SETTINGS_TAB = 3
        private const val SETTINGS_SYNC = 1
        private const val STATE_TAB = "tab"
        private const val STATE_SETTINGS = "settings"
        private const val REQUEST_READ_CONTACTS = 43
        private const val REQUEST_PICK_CONTACT = 44
        private const val REQUEST_CONTACT_ACCOUNT = 46
        private const val REQUEST_NOTIFICATIONS = 47
        private const val REQUEST_IMPORT_VCF = 48
        private const val REQUEST_EXPORT_FILE = 49
        private const val REQUEST_CALENDAR = 51
        private const val REQUEST_IMPORT_ICS = 52
        private const val REQUEST_EXPORT_ICS = 53
        // 50 et 54 sont pris par BackupUi, qui reçoit les réponses en premier.
        private const val REQUEST_INSPECT_CONTACT = 55
        const val ACTION_SYNC_SHORTCUT = "fr.pimsync.prototype.action.SYNC"
        private const val GUIDE_CONTACTS_STEP = 9
        private const val GUIDE_CONTACT_PREVIEW_STEP = 10
        private const val GUIDE_NATIVE_ACCOUNT_STEP = 11
        private const val KEY_SESSION_CODE = "guided_session_code"
        private const val KEY_GUIDE_STEP = "guided_step"
        private const val KEY_GUIDE_RESULTS = "guided_results"
    }
}
