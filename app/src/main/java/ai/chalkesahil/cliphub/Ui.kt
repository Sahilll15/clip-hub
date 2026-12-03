package ai.chalkesahil.cliphub

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Small view-building kit so the screen reads top to bottom without XML. */
object Palette {
    const val BG = 0xFF0B0B0C.toInt()
    const val PANEL = 0xFF151517.toInt()
    const val PANEL_HI = 0xFF1C1C1F.toInt()
    const val LINE = 0xFF26262A.toInt()
    const val TEXT = 0xFFF2F2F0.toInt()
    const val MUTED = 0xFF8D8D93.toInt()
    const val ACCENT = 0xFFFF7A1A.toInt()
    const val ACCENT_INK = 0xFF1A0D02.toInt()
    const val ACCENT_SOFT = 0x33FF7A1A
    const val GREEN = 0xFF4ADE80.toInt()
    const val GREEN_SOFT = 0x264ADE80
    const val RED = 0xFFF87171.toInt()
}

class Ui(private val ctx: Context) {
    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    fun dpf(v: Float) = v * ctx.resources.displayMetrics.density

    fun text(
        s: CharSequence,
        size: Float,
        color: Int = Palette.TEXT,
        bold: Boolean = false,
        mono: Boolean = false,
        lines: Int = Int.MAX_VALUE,
    ) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        typeface = Typeface.create(
            if (mono) Typeface.MONOSPACE else Typeface.create("sans-serif", Typeface.NORMAL),
            if (bold) Typeface.BOLD else Typeface.NORMAL,
        )
        maxLines = lines
        if (lines != Int.MAX_VALUE) ellipsize = android.text.TextUtils.TruncateAt.END
        includeFontPadding = false
        setLineSpacing(0f, 1.15f)
    }

    fun rounded(color: Int, radius: Int = 18, stroke: Int = 0, strokeColor: Int = Palette.LINE) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpf(radius.toFloat())
            if (stroke > 0) setStroke(dp(stroke), strokeColor)
        }

    fun column(padH: Int = 0, padV: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    fun row(gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        this.gravity = gravity
    }

    fun card(padding: Int = 18, color: Int = Palette.PANEL, stroke: Boolean = true) = column(padding, padding).apply {
        background = rounded(color, stroke = if (stroke) 1 else 0)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
    }

    fun space(h: Int) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    fun weight() = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    fun dot(color: Int, size: Int = 8) = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    fun icon(res: Int, tint: Int, size: Int = 20) = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** Round tile holding an icon, used for device rows. */
    fun iconTile(res: Int, tint: Int, bg: Int) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        background = rounded(bg, radius = 12)
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) }
        addView(icon(res, tint))
    }

    fun pill(label: String, fg: Int, bg: Int, withDot: Boolean = false) = row().apply {
        background = rounded(bg, radius = 99)
        setPadding(dp(10), dp(5), dp(12), dp(5))
        if (withDot) {
            addView(dot(fg, 7))
            addView(space(0).apply { layoutParams = LinearLayout.LayoutParams(dp(7), 1) })
        }
        addView(text(label, 12f, fg, bold = true))
    }

    fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Palette.ACCENT_INK else Palette.TEXT)
        background = rounded(if (primary) Palette.ACCENT else Palette.PANEL_HI, radius = 14, stroke = if (primary) 0 else 1)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        isClickable = true
        foreground = ctx.getDrawable(android.R.drawable.list_selector_background)
        setOnClickListener { onClick() }
    }

    fun textButton(label: String, color: Int = Palette.ACCENT, onClick: () -> Unit) = text(label, 14f, color, bold = true).apply {
        setPadding(dp(8), dp(6), dp(8), dp(6))
        setOnClickListener { onClick() }
    }

    fun sectionHeader(title: String, trailing: View? = null) = row().apply {
        setPadding(dp(4), dp(18), dp(4), dp(10))
        addView(text(title, 13f, Palette.MUTED, bold = true).apply { letterSpacing = 0.06f })
        addView(weight())
        trailing?.let { addView(it) }
    }

    fun qr(content: String, sizePx: Int): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val px = IntArray(m.width * m.height)
        for (y in 0 until m.height) for (x in 0 until m.width) {
            px[y * m.width + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    }
}
