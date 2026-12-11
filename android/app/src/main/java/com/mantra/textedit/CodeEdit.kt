package com.mantra.textedit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import kotlin.math.abs
import kotlin.math.max

/** The text with its line numbers. A tap on a number selects that row and copies it without trailing spaces. */
class CodeEdit(c: Context) : EditText(c) {
    var onRowCopied: ((Int) -> Unit)? = null
    var locked = false          // read only: nothing typed changes the text
    var loading = false         // the app itself is changing the text
    var matches: List<IntRange> = emptyList()
    var current = -1
    var spoken: IntRange? = null   // v5: the word the voice is saying, drawn red
    private val spokenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6E53935.toInt() }
    private var starts = intArrayOf(0)
    private var gutter = 0
    private var digits = 0
    private val d = resources.displayMetrics.density
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF636D83.toInt(); typeface = Typeface.MONOSPACE; textAlign = Paint.Align.RIGHT }
    private val gutterPaint = Paint().apply { color = 0xFF282C34.toInt() }
    private val rowPaint = Paint().apply { color = 0xFF2F3541.toInt() }
    private val matchPaint = Paint().apply { color = 0x66C9A227 }
    private val curPaint = Paint().apply { color = 0xCCE0902A.toInt() }
    private val clip = Rect()
    private val path = Path()
    private var downY = 0f

    init {
        typeface = Typeface.MONOSPACE
        background = null
        gravity = Gravity.TOP or Gravity.START
        setTextColor(0xFFABB2BF.toInt())
        highlightColor = 0x664D8DFF
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setHorizontallyScrolling(false)
        filters = arrayOf(InputFilter { _, _, _, dest, ds, de -> if (locked && !loading) dest.subSequence(ds, de) else null })
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) { rebuild() }
        })
        rebuild()
    }

    fun setFont(sp: Float) { textSize = sp; numPaint.textSize = textSize * 0.85f; digits = 0; rebuild() }

    private fun rebuild() {
        starts = TextLogic.lineStarts(text)
        val n = max(2, starts.size.toString().length)
        if (n != digits) {
            digits = n
            gutter = (numPaint.measureText("0".repeat(n)) + 22 * d).toInt()
            setPadding(gutter + (8 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (160 * d).toInt())
        }
    }

    fun rowCount() = starts.size
    fun rowStart(row: Int) = starts[row.coerceIn(0, starts.size - 1)]
    fun rowEnd(row: Int): Int = if (row + 1 < starts.size) starts[row + 1] - 1 else text.length

    /** SHFT of the key row: while on, a tap moves the END of the selection and the start stays where it was. */
    var shiftOn = false
    var shiftAnchor = 0

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (shiftOn && selStart == selEnd && selStart != shiftAnchor && shiftAnchor in 0..length()) { setSelection(shiftAnchor, selStart); return }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout
        if (l == null) { super.onDraw(canvas); return }
        canvas.getClipBounds(clip)
        val top = totalPaddingTop
        val first = l.getLineForVertical(clip.top - top)
        val last = l.getLineForVertical(clip.bottom - top)
        val len = text.length
        // the row the cursor is in
        val sel = selectionStart
        if (sel in 0..len && starts.isNotEmpty()) {
            val row = TextLogic.lineOf(starts, sel)
            val t = l.getLineTop(l.getLineForOffset(rowStart(row).coerceAtMost(len))) + top
            val b = l.getLineBottom(l.getLineForOffset(rowEnd(row).coerceAtMost(len))) + top
            canvas.drawRect(gutter.toFloat(), t.toFloat(), width.toFloat(), b.toFloat(), rowPaint)
        }
        // what the search found
        if (matches.isNotEmpty()) {
            val from = l.getLineStart(first); val to = l.getLineEnd(last)
            canvas.save(); canvas.translate(totalPaddingLeft.toFloat(), top.toFloat())
            for ((i, m) in matches.withIndex()) {
                if (m.last < from) continue
                if (m.first > to) break
                if (m.last + 1 > len) break
                l.getSelectionPath(m.first, m.last + 1, path)
                canvas.drawPath(path, if (i == current) curPaint else matchPaint)
            }
            canvas.restore()
        }
        spoken?.let { w ->
            if (w.first >= 0 && w.last + 1 <= len) {
                canvas.save(); canvas.translate(totalPaddingLeft.toFloat(), top.toFloat())
                l.getSelectionPath(w.first, w.last + 1, path); canvas.drawPath(path, spokenPaint)
                canvas.restore()
            }
        }
        super.onDraw(canvas)
        // the numbers, one for each real line, on its first visual row
        canvas.drawRect(0f, clip.top.toFloat(), gutter.toFloat(), clip.bottom.toFloat(), gutterPaint)
        val right = gutter - 10 * d
        for (i in first..last) {
            val s = l.getLineStart(i)
            if (s == 0 || (s - 1 < len && text[s - 1] == '\n')) {
                canvas.drawText((TextLogic.lineOf(starts, s) + 1).toString(), right, (l.getLineBaseline(i) + top).toFloat(), numPaint)
            }
        }
    }

    private var gutterTouch = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { gutterTouch = e.x < gutter; downY = e.y }
        if (gutterTouch) {
            if (e.actionMasked == MotionEvent.ACTION_UP && abs(e.y - downY) < ViewConfiguration.get(context).scaledTouchSlop) selectRowAt(e.y)
            return true
        }
        return super.onTouchEvent(e)
    }

    private fun selectRowAt(y: Float) {
        val l = layout ?: return
        val line = l.getLineForVertical((y + scrollY - totalPaddingTop).toInt())
        selectRow(TextLogic.lineOf(starts, l.getLineStart(line)))
    }

    /** Selects the whole row and puts it on the clipboard, without the spaces after its last word. */
    fun selectRow(row: Int) {
        val s = rowStart(row); val e = rowEnd(row)
        requestFocus()
        setSelection(s, e)
        copyTrimmed(text.subSequence(s, e))
        onRowCopied?.invoke(row + 1)
    }

    fun copyTrimmed(t: CharSequence) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("text", TextLogic.trimCopy(t)))
    }

    /** Copy and Cut from the selection menu and from a keyboard: always without trailing spaces. */
    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.copy || id == android.R.id.cut) {
            val a = minOf(selectionStart, selectionEnd); val b = maxOf(selectionStart, selectionEnd)
            if (a < 0 || a == b) return super.onTextContextMenuItem(id)
            copyTrimmed(text.subSequence(a, b))
            if (id == android.R.id.cut) text.delete(a, b) else setSelection(b)
            return true
        }
        return super.onTextContextMenuItem(id)
    }
}
