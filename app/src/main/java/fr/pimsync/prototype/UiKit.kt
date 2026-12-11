package fr.pimsync.prototype

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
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
        background = rounded(ACCENT, 26)
        minHeight = dp(52)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    fun Context.secondaryButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        setTextColor(TEXT)
        background = rounded(CARD, 14, BORDER)
        minHeight = dp(52)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(16), 0, dp(16), 0)
        stateListAnimator = null
        setOnClickListener { action() }
    }

    /** Ligne cliquable : titre, sous-titre, chevron. */
    fun Context.actionRow(title: String, subtitle: String, action: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(CARD, 14, BORDER)
        minimumHeight = dp(64)
        setPadding(dp(16), dp(10), dp(14), dp(10))
        isClickable = true
        isFocusable = true
        contentDescription = "$title. $subtitle"
        setOnClickListener { action() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 16f, bold = true))
            addView(text(subtitle, 13f, MUTED))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text("›", 24f, MUTED))
    }
}
