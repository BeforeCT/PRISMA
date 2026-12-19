package app.lite.container

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/*
 * Design system: a Cupertino-inspired look built from plain Android views.
 * Everything is drawn with GradientDrawable, Canvas paths and system fonts, so
 * it adds no libraries, images or fonts to the APK.
 */

/** Colours for one appearance. Values follow the iOS system palette. */
class Palette(val night: Boolean) {
    val bg = if (night) 0xFF000000.toInt() else 0xFFF2F2F7.toInt()
    val card = if (night) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
    val sheet = if (night) 0xFF1C1C1E.toInt() else 0xFFF2F2F7.toInt()
    val sheetField = if (night) 0xFF2C2C2E.toInt() else 0xFFFFFFFF.toInt()
    val fill = if (night) 0x3D767680 else 0x1F767680
    val label = if (night) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    val label2 = if (night) 0x99EBEBF5.toInt() else 0x993C3C43.toInt()
    val label3 = if (night) 0x4DEBEBF5 else 0x4D3C3C43
    val separator = if (night) 0x29FFFFFF else 0x1A000000
    val tint = if (night) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
    val red = if (night) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    val green = if (night) 0xFF30D158.toInt() else 0xFF34C759.toInt()
    val orange = if (night) 0xFFFF9F0A.toInt() else 0xFFFF9500.toInt()
    val toggleOff = if (night) 0xFF39393D.toInt() else 0xFFE9E9EA.toInt()
    /** Translucent surface for floating bars. */
    val glass = if (night) 0xE0262628.toInt() else 0xEBFFFFFF.toInt()
    val glassStroke = if (night) 0x24FFFFFF else 0x12000000
    val press = if (night) 0x1FFFFFFF else 0x14000000
    val avatars = intArrayOf(
        0xFF0A84FF.toInt(), 0xFF30B0C7.toInt(), 0xFF34C759.toInt(), 0xFFFF9500.toInt(),
        0xFFFF375F.toInt(), 0xFFAF52DE.toInt(), 0xFF5E5CE6.toInt(), 0xFFA2845E.toInt(),
    )

    companion object {
        private val light = Palette(false)
        private val dark = Palette(true)
        fun of(ctx: Context) =
            if (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) dark else light
    }
}

val Context.pal get() = Palette.of(this)
fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Float) = v * resources.displayMetrics.density
fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeWidth: Int = 1) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
    if (stroke != 0) setStroke(strokeWidth, stroke)
}

/** [content] with a rounded press highlight on top. */
fun Context.pressable(content: Drawable?, radius: Float): Drawable =
    RippleDrawable(ColorStateList.valueOf(pal.press), content, rounded(Color.WHITE, radius))

private fun weight(w: Int): Typeface =
    if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, w, false)
    else Typeface.create(if (w >= 600) "sans-serif-medium" else "sans-serif", if (w >= 700) Typeface.BOLD else Typeface.NORMAL)

enum class Type(val sp: Float, val weight: Int, val tracking: Float) {
    LargeTitle(32f, 700, -0.02f),
    Title(20f, 700, -0.015f),
    Headline(17f, 600, -0.01f),
    Body(16f, 400, -0.005f),
    Callout(15f, 400, 0f),
    Footnote(13f, 400, 0f),
    Caption(11f, 500, 0.01f),
}

fun Context.text(s: CharSequence, type: Type = Type.Body, color: Int = pal.label, lines: Int = 0) = TextView(this).apply {
    text = s
    textSize = type.sp
    typeface = weight(type.weight)
    letterSpacing = type.tracking
    setTextColor(color)
    includeFontPadding = false
    if (lines > 0) {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }
}

/** Small uppercase label above a group of fields. */
fun Context.caption(s: String) = text(s.uppercase(), Type.Caption, pal.label2).apply {
    setPadding(dp(4), dp(14), dp(4), dp(6))
}

/** Stroke icons drawn on a 24 x 24 grid, in the spirit of SF Symbols. */
enum class Glyph {
    Plus, Close, Back, Forward, Chevron, Search, More, Reload, Cookie, Globe, Shield, Grid, Download, Copy, List, Check, Upload, Star, Sort, Filter, Gear, Key
}

class Icon(private val glyph: Glyph, color: Int, private val strokeUnits: Float = 1.9f, private val filled: Boolean = false) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    private fun line(vararg p: Float) {
        path.moveTo(p[0], p[1])
        var i = 2
        while (i < p.size) {
            path.lineTo(p[i], p[i + 1])
            i += 2
        }
    }

    private fun dot(c: Canvas, x: Float, y: Float, r: Float) {
        paint.style = Paint.Style.FILL
        c.drawCircle(x, y, r, paint)
        paint.style = Paint.Style.STROKE
    }

    override fun draw(c: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        c.save()
        c.translate(b.left + (b.width() - 24 * s) / 2, b.top + (b.height() - 24 * s) / 2)
        c.scale(s, s)
        paint.strokeWidth = strokeUnits
        path.rewind()
        when (glyph) {
            Glyph.Plus -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            Glyph.Gear -> {
                path.addCircle(12f, 12f, 2.8f, Path.Direction.CW)
                path.addCircle(12f, 12f, 6.4f, Path.Direction.CW)
                for (k in 0 until 8) {
                    val a = Math.PI * k / 4
                    val (cos, sin) = Math.cos(a).toFloat() to Math.sin(a).toFloat()
                    line(12f + 6.4f * cos, 12f + 6.4f * sin, 12f + 8.8f * cos, 12f + 8.8f * sin)
                }
            }
            Glyph.Key -> {
                path.addCircle(8f, 12f, 3.6f, Path.Direction.CW)
                line(11.6f, 12f, 20f, 12f)
                line(16.4f, 12f, 16.4f, 15.2f)
                line(20f, 12f, 20f, 15.2f)
            }
            Glyph.Close -> { line(6.5f, 6.5f, 17.5f, 17.5f); line(17.5f, 6.5f, 6.5f, 17.5f) }
            Glyph.Back -> line(14.5f, 5f, 7.5f, 12f, 14.5f, 19f)
            Glyph.Forward -> line(9.5f, 5f, 16.5f, 12f, 9.5f, 19f)
            Glyph.Chevron -> line(10f, 7.5f, 14.5f, 12f, 10f, 16.5f)
            Glyph.Check -> line(5.5f, 12.5f, 10f, 17f, 18.5f, 7.5f)
            // Lines growing shorter beside an arrow pointing down: "in this order".
            Glyph.Sort -> { line(4f, 7f, 13f, 7f); line(4f, 12f, 11f, 12f); line(4f, 17f, 9f, 17f); line(17.5f, 6f, 17.5f, 18f); line(14f, 14.5f, 17.5f, 18f, 21f, 14.5f) }
            // Lines growing shorter towards the bottom, like a funnel: "only some of these".
            Glyph.Filter -> { line(4f, 7f, 20f, 7f); line(7f, 12f, 17f, 12f); line(10f, 17f, 14f, 17f) }
            Glyph.Search -> { path.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW); line(15f, 15f, 19.5f, 19.5f) }
            Glyph.More -> { dot(c, 5.5f, 12f, 1.7f); dot(c, 12f, 12f, 1.7f); dot(c, 18.5f, 12f, 1.7f) }
            Glyph.Reload -> {
                rect.set(5f, 5f, 19f, 19f)
                path.addArc(rect, -40f, -280f)
                line(18.4f, 3.8f, 18.4f, 8.2f, 14f, 8.2f)
            }
            Glyph.Cookie -> {
                path.addCircle(12f, 12f, 8f, Path.Direction.CW)
                dot(c, 9f, 9.5f, 1.2f); dot(c, 14.5f, 11f, 1.2f); dot(c, 10.5f, 15f, 1.2f)
            }
            Glyph.Globe -> {
                path.addCircle(12f, 12f, 8f, Path.Direction.CW)
                rect.set(8.5f, 4f, 15.5f, 20f)
                path.addOval(rect, Path.Direction.CW)
                line(4f, 12f, 20f, 12f)
            }
            Glyph.Shield -> {
                path.moveTo(12f, 3.5f)
                path.lineTo(18.5f, 6f)
                path.lineTo(18.5f, 11.5f)
                path.cubicTo(18.5f, 15.5f, 15.8f, 18.8f, 12f, 20.5f)
                path.cubicTo(8.2f, 18.8f, 5.5f, 15.5f, 5.5f, 11.5f)
                path.lineTo(5.5f, 6f)
                path.close()
            }
            Glyph.Grid -> for ((x, y) in listOf(4.5f to 4.5f, 13.5f to 4.5f, 4.5f to 13.5f, 13.5f to 13.5f)) {
                rect.set(x, y, x + 6f, y + 6f)
                path.addRoundRect(rect, 1.6f, 1.6f, Path.Direction.CW)
            }
            Glyph.Download -> { line(12f, 4f, 12f, 14f); line(8f, 10f, 12f, 14f, 16f, 10f); line(5f, 15f, 5f, 19.5f, 19f, 19.5f, 19f, 15f) }
            Glyph.Upload -> { line(12f, 14f, 12f, 4f); line(8f, 8f, 12f, 4f, 16f, 8f); line(5f, 15f, 5f, 19.5f, 19f, 19.5f, 19f, 15f) }
            Glyph.Copy -> {
                rect.set(8.5f, 8.5f, 19.5f, 19.5f)
                path.addRoundRect(rect, 2.4f, 2.4f, Path.Direction.CW)
                path.moveTo(15.5f, 5.5f)
                path.cubicTo(15.5f, 4.9f, 15.1f, 4.5f, 14.5f, 4.5f)
                path.lineTo(6.5f, 4.5f)
                path.cubicTo(5.4f, 4.5f, 4.5f, 5.4f, 4.5f, 6.5f)
                path.lineTo(4.5f, 14.5f)
                path.cubicTo(4.5f, 15.1f, 4.9f, 15.5f, 5.5f, 15.5f)
            }
            Glyph.Star -> {
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) 8.4f else 3.7f
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    val x = 12f + r * Math.cos(a).toFloat()
                    val y = 12.6f + r * Math.sin(a).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            Glyph.List -> { line(9f, 6.5f, 19.5f, 6.5f); line(9f, 12f, 19.5f, 12f); line(9f, 17.5f, 19.5f, 17.5f); dot(c, 5f, 6.5f, 1.1f); dot(c, 5f, 12f, 1.1f); dot(c, 5f, 17.5f, 1.1f) }
        }
        if (filled) paint.style = Paint.Style.FILL_AND_STROKE
        c.drawPath(path, paint)
        paint.style = Paint.Style.STROKE
        c.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Round icon button with a 44dp touch target. */
fun Context.iconButton(glyph: Glyph, color: Int = pal.tint, description: String, onClick: (View) -> Unit) = ImageView(this).apply {
    setImageDrawable(Icon(glyph, color))
    val pad = dp(10)
    setPadding(pad, pad, pad, pad)
    background = pressable(null, dpf(22f))
    contentDescription = description
    setOnClickListener(onClick)
    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
}

/** Icon over a caption, for the floating bottom bar. */
fun Context.barItem(glyph: Glyph, label: String, color: Int = pal.tint, onClick: (View) -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    background = pressable(null, dpf(18f))
    addView(ImageView(context).apply { setImageDrawable(Icon(glyph, color)) }, LinearLayout.LayoutParams(dp(24), dp(24)))
    addView(text(label, Type.Caption, color, 1).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
    contentDescription = label
    setOnClickListener(onClick)
    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
}

/** Floating translucent pill that holds [items]. */
fun Context.glassBar(vararg items: View) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    background = rounded(pal.glass, dpf(30f), pal.glassStroke, dp(1))
    elevation = dpf(10f)
    setPadding(dp(8), dp(6), dp(8), dp(6))
    items.forEach { addView(it) }
}

fun Context.hairline() = View(this).apply {
    setBackgroundColor(pal.separator)
    layoutParams = LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2))
}

/** Filled, rounded text field. */
fun Context.field(hint: String, value: String = "", multiline: Boolean = false, onSheet: Boolean = true) = EditText(this).apply {
    this.hint = hint
    setText(value)
    textSize = Type.Body.sp
    setTextColor(pal.label)
    setHintTextColor(pal.label3)
    background = rounded(if (onSheet) pal.sheetField else pal.fill, dpf(12f))
    setPadding(dp(14), dp(13), dp(14), dp(13))
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
    if (multiline) {
        minLines = 3
        maxLines = 8
        gravity = Gravity.TOP
    } else {
        isSingleLine = true
    }
}

/** Search field with a magnifier, used at the top of lists. */
fun Context.searchField(hint: String, onChange: (String) -> Unit): View {
    val edit = field(hint, onSheet = false).apply {
        background = null
        setPadding(dp(8), dp(10), dp(12), dp(10))
        addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = onChange(s.toString())
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        })
    }
    return LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(pal.fill, dpf(12f))
        setPadding(dp(10), 0, 0, 0)
        addView(ImageView(context).apply { setImageDrawable(Icon(Glyph.Search, pal.label2, 2.1f)) }, LinearLayout.LayoutParams(dp(18), dp(18)))
        addView(edit, LinearLayout.LayoutParams(0, -2, 1f))
    }
}

/** Full-width button. [filled] is the primary action; otherwise a tinted text button. */
fun Context.button(label: String, filled: Boolean = true, color: Int = pal.tint, onClick: (View) -> Unit) =
    text(label, Type.Headline, if (filled) Color.WHITE else color).apply {
        gravity = Gravity.CENTER
        background = pressable(rounded(if (filled) color else pal.sheetField, dpf(14f)), dpf(14f))
        setPadding(dp(16), dp(15), dp(16), dp(15))
        setOnClickListener(onClick)
    }

/** iOS-style switch. */
class Toggle(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pos = 0f
    private var anim: ValueAnimator? = null
    var onChange: ((Boolean) -> Unit)? = null
    var isOn = false
        private set

    init {
        isClickable = true
        setOnClickListener {
            set(!isOn, animate = true)
            onChange?.invoke(isOn)
        }
    }

    fun set(on: Boolean, animate: Boolean = false) {
        isOn = on
        anim?.cancel()
        val target = if (on) 1f else 0f
        if (!animate) {
            pos = target
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(pos, target).apply {
            duration = 160
            addUpdateListener {
                pos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(context.dp(51), context.dp(31))

    override fun onDraw(c: Canvas) {
        val p = context.pal
        val h = height.toFloat()
        val w = width.toFloat()
        paint.clearShadowLayer()
        paint.color = blend(p.toggleOff, p.green, pos)
        c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
        val r = h / 2 - context.dpf(2f)
        val x = h / 2 + (w - h) * pos
        paint.color = Color.WHITE
        paint.setShadowLayer(context.dpf(2f), 0f, context.dpf(1f), 0x33000000)
        c.drawCircle(x, h / 2, r, paint)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int) = ((a shr shift and 0xFF) + ((b shr shift and 0xFF) - (a shr shift and 0xFF)) * t).toInt()
        return Color.argb(255, ch(16), ch(8), ch(0))
    }
}

/** A label with a [Toggle] on the right, on a field-coloured row. */
fun Context.toggleRow(label: String, on: Boolean, onChange: ((Boolean) -> Unit)? = null): Pair<View, Toggle> {
    val toggle = Toggle(this).apply {
        set(on)
        this.onChange = onChange
    }
    val row = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(pal.sheetField, dpf(12f))
        setPadding(dp(14), dp(8), dp(12), dp(8))
        addView(text(label, Type.Body), LinearLayout.LayoutParams(0, -2, 1f))
        addView(toggle)
    }
    return row to toggle
}

/** Segmented control. */
fun Context.segmented(options: List<String>, selected: Int, onChange: (Int) -> Unit): View {
    val box = LinearLayout(this).apply {
        background = rounded(pal.fill, dpf(10f))
        setPadding(dp(2), dp(2), dp(2), dp(2))
    }
    fun paint(sel: Int) {
        for (i in 0 until box.childCount) {
            val t = box.getChildAt(i) as TextView
            t.background = if (i == sel) rounded(if (pal.night) 0xFF636366.toInt() else Color.WHITE, dpf(8f)) else null
            t.elevation = if (i == sel) dpf(1.5f) else 0f
        }
    }
    options.forEachIndexed { i, o ->
        box.addView(text(o, Type.Footnote, pal.label, 1).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setOnClickListener {
                paint(i)
                onChange(i)
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }
    paint(selected)
    return box
}

/** Status and navigation bars take the page colour, with dark icons in light mode. */
fun Activity.styleWindow() {
    val p = pal
    window.statusBarColor = p.bg
    window.navigationBarColor = p.bg
    window.decorView.setBackgroundColor(p.bg)
    @Suppress("DEPRECATION")
    window.decorView.systemUiVisibility = if (p.night) 0 else
        View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
}

/**
 * Bottom sheet: rounded top corners, grabber, optional title. On Android 12+
 * the screen behind it is blurred by the window compositor, which costs the
 * app nothing.
 */
class Sheet(private val activity: Activity, title: String? = null, message: String? = null) {
    val dialog = Dialog(activity)
    private val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    init {
        val p = activity.pal
        val d = activity
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val panel = LinearLayout(d).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(p.sheet)
                val r = d.dpf(26f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(d.dp(16), d.dp(8), d.dp(16), d.dp(20))
            addView(View(d).apply { background = rounded(p.label3, d.dpf(3f)) },
                LinearLayout.LayoutParams(d.dp(36), d.dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = d.dp(10) })
            if (title != null) addView(d.text(title, Type.Title).apply { gravity = Gravity.CENTER; setPadding(0, d.dp(4), 0, d.dp(4)) })
            if (message != null) addView(d.text(message, Type.Callout, p.label2).apply {
                gravity = Gravity.CENTER
                setLineSpacing(d.dpf(3f), 1f)
                setPadding(d.dp(8), d.dp(6), d.dp(8), d.dp(6))
            })
            addView(ScrollView(d).apply {
                isVerticalScrollBarEnabled = false
                addView(body)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        dialog.setContentView(panel)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setDimAmount(if (p.night) 0.55f else 0.3f)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            navigationBarColor = p.sheet
            if (Build.VERSION.SDK_INT >= 31) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = d.dp(18) }
            }
        }
    }

    fun add(v: View, top: Int = 8): Sheet {
        body.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(top) })
        return this
    }

    /** Adds a button; it closes the sheet unless [keepOpen]. */
    fun action(label: String, filled: Boolean = true, color: Int = activity.pal.tint, keepOpen: Boolean = false, onClick: () -> Unit): Sheet =
        add(activity.button(label, filled, color) {
            if (!keepOpen) dismiss()
            onClick()
        }, if (filled) 16 else 8)

    fun cancel(label: String = "Batal") = action(label, filled = false, color = activity.pal.label2) {}

    fun show(): Sheet {
        // An activity that is going away cannot own a window; showing one would crash the app.
        if (activity.isFinishing || activity.isDestroyed) return this
        try {
            dialog.show()
        } catch (_: WindowManager.BadTokenException) {
            // The activity lost its window between the check and the call.
        }
        return this
    }

    fun dismiss() {
        try {
            if (dialog.isShowing) dialog.dismiss()
        } catch (_: IllegalArgumentException) {
            // The window is already gone, for example after the activity was destroyed.
        }
    }
}

/**
 * A menu that drops down from the control that was pressed. What is chosen now carries a tick.
 * Only one is open at a time.
 */
class Dropdown(private val activity: Activity) {
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, activity.dp(6), 0, activity.dp(6))
    }
    /** The rows of the menu. */
    val view: View get() = body
    private var popup: android.widget.PopupWindow? = null

    fun header(label: String): Dropdown {
        body.addView(activity.text(label.uppercase(), Type.Caption, activity.pal.label2, 1).apply { setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(4)) })
        return this
    }

    fun divider(): Dropdown {
        body.addView(View(activity).apply { setBackgroundColor(activity.pal.separator) }, LinearLayout.LayoutParams(-1, maxOf(1, activity.dp(1) / 2)).apply {
            topMargin = activity.dp(6)
            bottomMargin = activity.dp(6)
        })
        return this
    }

    fun item(label: String, ticked: Boolean = false, run: () -> Unit): Dropdown {
        val p = activity.pal
        body.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(44)
            setPadding(activity.dp(16), activity.dp(8), activity.dp(14), activity.dp(8))
            background = activity.pressable(null, 0f)
            contentDescription = if (ticked) "$label, dipilih" else label
            addView(activity.text(label, Type.Body, if (ticked) p.tint else p.label, 1), LinearLayout.LayoutParams(0, -2, 1f))
            if (ticked) addView(ImageView(activity).apply { setImageDrawable(Icon(Glyph.Check, p.tint, 2.4f)) }, LinearLayout.LayoutParams(activity.dp(18), activity.dp(18)).apply { marginStart = activity.dp(12) })
            setOnClickListener {
                dismiss()
                run()
            }
        })
        return this
    }

    fun show(anchor: View) {
        // An activity that is going away cannot own a window.
        if (activity.isFinishing || activity.isDestroyed) return
        close()
        val p = activity.pal
        val width = minOf(activity.dp(264), activity.resources.displayMetrics.widthPixels - activity.dp(24))
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            background = rounded(p.sheetField, activity.dpf(14f))
            clipToOutline = true
            addView(body)
        }
        body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val w = android.widget.PopupWindow(scroll, width, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        w.setBackgroundDrawable(rounded(p.sheetField, activity.dpf(14f), p.glassStroke, activity.dp(1)))
        w.elevation = activity.dpf(12f)
        w.isOutsideTouchable = true
        // A long menu (many groups) scrolls inside the room there is below the control.
        val room = w.getMaxAvailableHeight(anchor)
        if (room > 0 && body.measuredHeight > room) w.height = room
        w.setOnDismissListener { if (current === this) current = null }
        try {
            w.showAsDropDown(anchor, 0, activity.dp(4), Gravity.END)
        } catch (_: WindowManager.BadTokenException) {
            return
        }
        popup = w
        current = this
    }

    fun dismiss() {
        try {
            popup?.dismiss()
        } catch (_: IllegalArgumentException) {
            // The window is already gone.
        }
        popup = null
        if (current === this) current = null
    }

    companion object {
        /** The menu that is open now, if any. */
        var current: Dropdown? = null
            private set

        fun close() {
            current?.dismiss()
        }
    }
}

class Choice(val label: String, val destructive: Boolean = false, val run: () -> Unit)

/** iOS-style action sheet: a grouped card of choices plus Cancel. */
fun Activity.actionSheet(title: String?, message: String?, choices: List<Choice>) {
    val p = pal
    val sheet = Sheet(this, title, message)
    val group = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(p.sheetField, dpf(14f))
        clipToOutline = true
    }
    choices.forEachIndexed { i, c ->
        if (i > 0) group.addView(hairline())
        group.addView(text(c.label, Type.Body, if (c.destructive) p.red else p.tint).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = pressable(null, 0f)
            setOnClickListener {
                sheet.dismiss()
                c.run()
            }
        })
    }
    sheet.add(group, 12).cancel().show()
}

fun Activity.confirm(title: String, message: String, action: String, destructive: Boolean = false, onOk: () -> Unit) {
    Sheet(this, title, message).action(action, color = if (destructive) pal.red else pal.tint, onClick = onOk).cancel().show()
}

fun Activity.notice(title: String, message: String, onClose: () -> Unit = {}) {
    Sheet(this, title, message).action("OK", onClick = onClose).show()
}

/** Page header: optional back button, large title and subtitle. */
class Header(ctx: Context, title: String, onBack: (() -> Unit)? = null) : LinearLayout(ctx) {
    val titleView = ctx.text(title, Type.LargeTitle, lines = 1)
    val subtitleView = ctx.text("", Type.Footnote, ctx.pal.label2, 1)
    val actions = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }

    init {
        orientation = VERTICAL
        setPadding(ctx.dp(20), ctx.dp(if (onBack != null) 4 else 18), ctx.dp(12), ctx.dp(8))
        if (onBack != null) {
            addView(ctx.iconButton(Glyph.Back, description = "Kembali") { onBack() }.apply {
                (layoutParams as LayoutParams).marginStart = -ctx.dp(12)
            })
        }
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(ctx).apply {
                orientation = VERTICAL
                addView(titleView)
                addView(subtitleView.apply { setPadding(0, ctx.dp(4), 0, 0) })
            }, LayoutParams(0, -2, 1f))
            addView(actions)
        })
    }
}

/** Circle with an initial, coloured by [seed]. */
fun Context.avatar(letter: String, seed: Long) = text(letter, Type.Headline, Color.WHITE).apply {
    gravity = Gravity.CENTER
    val colors = pal.avatars
    background = rounded(colors[(seed % colors.size).toInt().let { if (it < 0) it + colors.size else it }], dpf(20f))
    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
}

/** List row shaped as a card. The outer frame supplies the gaps between cards. */
fun Context.cardRow(): Pair<FrameLayout, LinearLayout> {
    val card = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = pressable(rounded(pal.card, dpf(16f)), dpf(16f))
        isDuplicateParentStateEnabled = true
        setPadding(dp(14), dp(12), dp(12), dp(12))
        minimumHeight = dp(64)
    }
    val frame = FrameLayout(this).apply {
        setPadding(dp(16), dp(4), dp(16), dp(4))
        addView(card, FrameLayout.LayoutParams(-1, -2))
    }
    return frame to card
}

/** Hides credentials when a proxy is shown in a list. */
fun maskProxy(p: String): String {
    if (p.isBlank()) return "Tanpa proxy"
    val at = p.lastIndexOf('@')
    val scheme = p.indexOf("://")
    if (at > 0) return (if (scheme in 1 until at) p.substring(0, scheme + 3) else "") + p.substring(at + 1)
    // host:port:user:password, as proxy sellers list them. Text restored from a backup can still be in this form.
    val body = if (scheme > 0) p.substring(scheme + 3) else p
    val parts = body.split(':')
    return if (parts.size >= 4 && !body.startsWith("[")) p.substring(0, p.length - body.length) + parts[0] + ":" + parts[1] else p
}

/**
 * Text for the clipboard that holds a secret (cookies, a crash report). The mark keeps Android 13
 * and later from showing it in the clipboard preview and keyboards from offering it as a suggestion.
 */
fun secretClip(label: String, text: String): android.content.ClipData = android.content.ClipData.newPlainText(label, text).apply {
    description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
}
