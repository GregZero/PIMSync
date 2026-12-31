package fr.pimsync.prototype

import android.content.Context
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import fr.pimsync.prototype.UiKit.dp
import fr.pimsync.prototype.UiKit.text

/** Ce que PIMSync est en train de faire (écritures, lectures, synchros), pour l'afficher sur tous les écrans. */
object Busy {
    /** Une synchro demandée est annoncée tout de suite ; si Android ne la lance pas dans ce délai, on n'attend plus. */
    private const val REQUEST_TIMEOUT_MILLIS = 10_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val running = linkedMapOf<Any, String>()
    private val views = mutableSetOf<BusyBar>()

    /** Lance [task] dans un fil à part ; [label] reste affiché jusqu'à sa fin, même en cas d'erreur. */
    fun thread(name: String, label: String, task: () -> Unit) {
        val token = Any()
        begin(token, label)
        Thread({ try { task() } finally { end(token) } }, name).start()
    }

    /** Synchro en cours ; appelé par les synchroniseurs, qui tournent dans le même processus. */
    fun <T> sync(authority: String, label: String, task: () -> T): T {
        val token = Any()
        begin(token, label)
        end(authority)
        return try { task() } finally { end(token) }
    }

    fun syncRequested(authority: String) {
        begin(authority, "Synchronisation demandée…")
        main.postDelayed({ end(authority) }, REQUEST_TIMEOUT_MILLIS)
    }

    private fun begin(token: Any, label: String) {
        synchronized(running) { running[token] = label }
        main.post(::refresh)
    }

    private fun end(token: Any) {
        val removed = synchronized(running) { running.remove(token) != null }
        if (removed) main.post(::refresh)
    }

    private fun refresh() {
        val label = synchronized(running) { running.values.lastOrNull() }
        views.forEach { it.show(label) }
    }

    fun attach(view: BusyBar) { views += view; refresh() }
    fun detach(view: BusyBar) { views -= view }
}

/** Barre animée et texte de l'action en cours. Sa place est toujours réservée : l'écran ne saute pas. */
class BusyBar(context: Context) : LinearLayout(context) {
    private val label = context.text("", 13f, UiKit.ACCENT).apply {
        setSingleLine(true)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(context.dp(20), 0, context.dp(20), 0)
    }

    init {
        orientation = VERTICAL
        visibility = View.INVISIBLE
        addView(label)
        addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(UiKit.ACCENT)
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(16)).apply { topMargin = -context.dp(4); bottomMargin = -context.dp(4) })
    }

    fun show(text: String?) {
        visibility = if (text == null) View.INVISIBLE else View.VISIBLE
        if (text != null) label.text = text
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Busy.attach(this) }
    override fun onDetachedFromWindow() { Busy.detach(this); super.onDetachedFromWindow() }
}
