package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Petits éléments d'interface partagés (cartes, boutons, lignes d'action), sans dépendance externe. */
object UiKit {
    val ACCENT = Color.parseColor("#2453B8")
    val GROUND = Color.parseColor("#F5F6F8")
    val CARD = Color.WHITE
    val BORDER = Color.parseColor("#E3E5EA")
    val TEXT = Color.parseColor("#1A1C20")
    val MUTED = Color.parseColor("#565B66")
    val OK = Color.parseColor("#1E8A4C")
    val WARN = Color.parseColor("#B4500C")
    val DANGER = Color.parseColor("#C0322B")
    val WARN_BG = Color.parseColor("#FFF1E6")
    val WARN_BORDER = Color.parseColor("#F4C79F")
    val WARN_TEXT = Color.parseColor("#6B2E00")

    fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    fun Context.rounded(fill: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            stroke?.let { setStroke(dp(1), it) }
        }

    /** Même forme que [rounded], avec un effet visible dès l'appui. */
    fun Context.pressable(fill: Int, radiusDp: Int, stroke: Int? = null, ripple: Int = 0x332453B8): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(ripple), rounded(fill, radiusDp, stroke), null)

    /** Effet d'appui pour une ligne posée dans une carte. */
    fun rowRipple() = RippleDrawable(ColorStateList.valueOf(0x222453B8), null, ColorDrawable(Color.WHITE))

    fun matchWidth(topMarginPx: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = topMarginPx }

    fun Context.card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, 18, BORDER)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    fun Context.text(value: CharSequence = "", sizeSp: Float = 15f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    fun Context.sectionTitle(value: String) = text(value.uppercase(), 13f, MUTED, bold = true).apply {
        letterSpacing = 0.04f
        setPadding(dp(4), dp(18), 0, dp(6))
    }

    fun Context.primaryButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        background = pressable(ACCENT, 26, null, 0x55FFFFFF)
        minHeight = dp(52)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    fun Context.secondaryButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        setTextColor(TEXT)
        background = pressable(CARD, 14, BORDER)
        minHeight = dp(52)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(16), 0, dp(16), 0)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    /** Couleur d'accent quand l'élément est coché, gris sinon. */
    fun checkedTint(unchecked: Int = MUTED) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(ACCENT, unchecked)
    )

    /** Ligne avec interrupteur ; toute la ligne est cliquable. */
    fun Context.switchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = pressable(CARD, 14, BORDER)
        minimumHeight = dp(64)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        val toggle = Switch(context).apply {
            isChecked = checked
            contentDescription = title
            thumbTintList = checkedTint(Color.parseColor("#FAFAFA"))
            trackTintList = checkedTint()
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        setOnClickListener { toggle.toggle() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, bold = true))
            addView(text(subtitle, 13f, MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(12) })
        addView(toggle)
    }

    /** Ligne cliquable : titre, sous-titre, chevron. [subtitleView] permet de mettre à jour la valeur affichée. */
    fun Context.actionRow(title: String, subtitle: String, subtitleView: TextView = text(subtitle, 13f, MUTED), action: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = pressable(CARD, 14, BORDER)
        minimumHeight = dp(64)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        isClickable = true
        isFocusable = true
        if (subtitle.isNotEmpty()) contentDescription = "$title. $subtitle"
        setOnClickListener { action() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, bold = true))
            addView(subtitleView)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("›", 24f, MUTED))
    }

    /** Une position d'un petit bouton à icônes. */
    class Step(val icon: Int, val label: String, val color: Int)

    val SHARE_STEPS = listOf(
        Step(R.drawable.ic_share_none, "Non partagé", Color.parseColor("#707780")), Step(R.drawable.ic_share_read, "Lecture seule", ACCENT),
        Step(R.drawable.ic_share_edit, "Modifiable", WARN), Step(R.drawable.ic_share_full, "Complet", OK)
    )

    fun Context.stepIcon(step: Step, color: Int) = ImageView(this).apply {
        setImageResource(step.icon)
        imageTintList = ColorStateList.valueOf(color)
    }

    /** Bouton compact : une icône par position, celle choisie est colorée. [name] : ce qui est réglé, pour les lecteurs d'écran. */
    fun Context.stepButton(steps: List<Step>, selected: Int, name: String, onPick: (Int) -> Unit) = LinearLayout(this).apply {
        background = rounded(GROUND, 12, BORDER)
        setPadding(dp(1), dp(1), dp(1), dp(1))
        steps.forEachIndexed { index, step ->
            val on = index == selected
            addView(stepIcon(step, if (on) Color.WHITE else MUTED).apply {
                background = if (on) rounded(step.color, 11) else pressable(GROUND, 11)
                setPadding(dp(9), dp(10), dp(9), dp(10))
                contentDescription = "$name : ${step.label}" + if (on) ", choisi" else ""
                isFocusable = true
                setOnClickListener { onPick(index) }
            }, LinearLayout.LayoutParams(dp(38), dp(40)))
        }
    }

    /** Une ligne : nom et état à gauche, bouton à positions à droite. */
    fun Context.stepRow(title: String, state: String, button: View) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        setPadding(dp(14), dp(8), dp(10), dp(8))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, bold = true))
            addView(text(state, 13f, MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        addView(button)
    }

    /** Ce que veut dire chaque icône. */
    fun Context.stepLegend(vararg lines: Pair<Step, String>) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), 0, dp(4), dp(8))
        lines.forEach { (step, explanation) ->
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(stepIcon(step, step.color), LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
                addView(text("${step.label} : $explanation", 13f, MUTED))
            }, matchWidth(dp(3)))
        }
    }

    /** Plusieurs lignes dans une même carte, séparées par un trait. */
    fun Context.group(vararg rows: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, 14, BORDER)
        clipToOutline = true
        setPadding(dp(1), dp(1), dp(1), dp(1))
        rows.forEachIndexed { index, row ->
            if (index > 0) addView(View(context).apply { setBackgroundColor(BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { leftMargin = dp(16) })
            if (row.isClickable) row.background = rowRipple()
            addView(row, matchWidth())
        }
    }

    /** Ligne toujours visible, mais grisée quand elle ne sert pas encore. */
    fun <T : View> T.activeIf(active: Boolean): T = apply {
        if (active) return@apply
        alpha = 0.4f
        fun off(view: View) { view.isEnabled = false; (view as? ViewGroup)?.let { for (i in 0 until it.childCount) off(it.getChildAt(i)) } }
        off(this)
    }

    /** « primary:Sync/PIMSync » → « Sync/PIMSync ». */
    fun folderName(tree: Uri): String = tree.lastPathSegment?.substringAfter(':')?.ifBlank { null } ?: "Racine du stockage"

    /** [submit] renvoie un message d'erreur (le formulaire reste ouvert, la saisie est gardée) ou null. */
    fun form(activity: Activity, title: String, message: String?, action: String, vararg fields: EditText, submit: () -> String?): AlertDialog = with(activity) {
        val error = text("", 14f, DANGER).apply { visibility = View.GONE; setPadding(0, dp(8), 0, 0) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(8), dp(22), 0)
                fields.forEach { addView(it, matchWidth()) }
                addView(error)
            })
            .setPositiveButton(action, null)
            .setNegativeButton("Annuler", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val problem = submit()
            if (problem == null) dialog.dismiss() else { error.text = problem; error.visibility = View.VISIBLE }
        }
        dialog
    }
}
