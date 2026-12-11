package com.mantra.textedit

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Edit(val start: Int, val removed: String, var inserted: String)

class Doc(val id: String, var name: String, var uri: String?, var text: String, var modified: Boolean, var sel: Int = 0, var scroll: Int = 0) {
    val undo = ArrayList<Edit>()
    val redo = ArrayList<Edit>()
}

class MainActivity : Activity() {
    private val docs = ArrayList<Doc>()
    private var cur = 0
    private lateinit var edit: CodeEdit
    private lateinit var scroll: ScrollView
    private lateinit var tabsRow: LinearLayout
    private lateinit var tabsScroll: HorizontalScrollView
    private lateinit var titleView: TextView
    private lateinit var subView: TextView
    private lateinit var pencil: ImageButton
    private lateinit var findPanel: LinearLayout
    private lateinit var findField: EditText
    private lateinit var replField: EditText
    private lateinit var countView: TextView
    private lateinit var fab: ImageButton
    private lateinit var keyRow: LinearLayout
    private lateinit var ctrlKey: TextView
    private lateinit var shiftKey: TextView
    private lateinit var undoKey: ImageButton
    private lateinit var redoKey: ImageButton
    private lateinit var saveDot: TextView
    private lateinit var speakKey: ImageButton
    private val speaker by lazy { Speaker(cacheDir) }
    private var ctrlOn = false
    private var editMode = true
    private var fontSp = 15f
    private var findShown = false
    private var optCase = false
    private var optWord = false
    private var optRegex = false
    private var switching = false
    private var undoing = false
    private var pendingRemoved = ""
    private var changed = false
    private var saveAsId: String? = null
    private val prefs by lazy { getSharedPreferences("session", Context.MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private val refind = Runnable { runFind(false) }
    private val autosave = Runnable { store() }   // v3: what is open is written a second after every change, so a killed app loses nothing
    private val docDir by lazy { File(filesDir, "docs").apply { mkdirs() } }

    private val BG = 0xFF282C34.toInt()
    private val BAR = 0xFF21252B.toInt()
    private val TABS = 0xFF1E2227.toInt()
    private val ACCENT = 0xFF4D8DFF.toInt()
    private val FG = 0xFFFFFFFF.toInt()
    private val DIM = 0xFF9AA1AD.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
    private fun doc() = docs[cur]

    private fun pressable(v: View, borderless: Boolean = true) {
        val tv = TypedValue()
        theme.resolveAttribute(if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground, tv, true)
        v.setBackgroundResource(tv.resourceId)
    }

    private fun icon(res: Int, desc: String, size: Int = 48, onClick: (View) -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(res); contentDescription = desc; pressable(this)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        setOnClickListener(onClick)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // the top bar: menu, name of the text, edit switch, more
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(BAR); setPadding(dp(4), 0, dp(4), 0) }
        top.addView(icon(R.drawable.ic_menu, "Files") { fileMenu(it) })
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)); pressable(this, false); setOnClickListener { rename(doc()) } }
        titleView = TextView(this).apply { setTextColor(FG); textSize = 19f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        subView = TextView(this).apply { setTextColor(DIM); textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.START }
        names.addView(titleView); names.addView(subView)
        top.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pencil = icon(R.drawable.ic_edit, "Editing on or off") { setEditMode(!editMode, true) }
        top.addView(pencil)
        top.addView(icon(R.drawable.ic_more, "More") { moreMenu(it) })
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        // the tabs
        tabsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(TABS) }
        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabsScroll.addView(tabsRow)
        root.addView(tabsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        // the text
        val mid = FrameLayout(this)
        scroll = ScrollView(this).apply { isFillViewport = true }
        edit = CodeEdit(this)
        edit.onRowCopied = { n -> toast("Line $n copied") }
        scroll.addView(edit, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mid.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fab = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close); contentDescription = "Open or close search"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BAR); setStroke(dp(1), FG) }
            setOnClickListener { showFind(!findShown) }
        }
        mid.addView(fab, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(14), dp(14)) })
        root.addView(mid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // search and replace at the bottom
        findPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BAR); setPadding(dp(8), dp(2), dp(4), dp(4)) }
        fun field(hint: String) = EditText(this).apply {
            this.hint = hint; setHintTextColor(DIM); setTextColor(FG); textSize = 17f; setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        findField = field("Search").apply { imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI }
        findField.setOnEditorActionListener { _, _, _ -> step(1); true }
        findField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) { runFind(true) }
        })
        r1.addView(findField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r1.addView(icon(R.drawable.ic_back, "Previous") { step(-1) })
        r1.addView(icon(R.drawable.ic_forward, "Next") { step(1) })
        r1.addView(icon(R.drawable.ic_settings, "Search options") { findOptions(it) })
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        replField = field("Replace").apply { imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI }
        r2.addView(replField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun word(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(FG); textSize = 14f; gravity = Gravity.CENTER; setPadding(dp(10), 0, dp(10), 0); pressable(this, false)
            minimumHeight = dp(48); setOnClickListener { f() }
        }
        r2.addView(word("Replace") { replaceOne() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        r2.addView(word("All") { replaceAll() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        countView = TextView(this).apply { setTextColor(FG); textSize = 15f; gravity = Gravity.CENTER; text = "0 of 0" }
        r2.addView(countView, LinearLayout.LayoutParams(dp(92), dp(48)))
        findPanel.addView(r1); findPanel.addView(r2)
        root.addView(findPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // the key row: the collapsed state of the search view
        keyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(BAR) }
        fun cell(v: View) = keyRow.addView(v, LinearLayout.LayoutParams(0, dp(52), 1f))
        fun key(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(FG); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; pressable(this); setOnClickListener { f() }
        }
        ctrlKey = key("CTRL") { ctrlOn = !ctrlOn; if (ctrlOn) toast("CTRL, then a letter: A C X V Z Y S F"); bar() }
        cell(ctrlKey)
        cell(icon(R.drawable.ic_tab, "Tab") { if (!locked()) { edit.requestFocus(); val a = minOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0); val b = maxOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(a); edit.text.replace(a, b, "\t") } })
        shiftKey = key("SHFT") {
            edit.shiftOn = !edit.shiftOn
            if (edit.shiftOn) { edit.shiftAnchor = minOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0); toast("SHFT: tap where the selection ends") }
            bar()
        }
        cell(shiftKey)
        undoKey = icon(R.drawable.ic_undo, "Undo") { undo() }; cell(undoKey)
        redoKey = icon(R.drawable.ic_redo, "Redo") { redo() }; cell(redoKey)
        cell(icon(R.drawable.ic_search, "Search") { showFind(true); findField.requestFocus(); (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(findField, 0) })
        val saveCell = FrameLayout(this)
        saveCell.addView(icon(R.drawable.ic_save, "Save") { save(false) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        saveDot = TextView(this).apply { text = "\u25CF"; textSize = 8f; setTextColor(0xFFF5C518.toInt()) }
        saveCell.addView(saveDot, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(10), 0) })
        cell(saveCell)
        // v5: read aloud with Marko's voice server; long press = voice and key
        speakKey = icon(R.drawable.ic_speak, "Read aloud") { readAloud() }
        speakKey.setOnLongClickListener { voiceMenu(it); true }
        cell(speakKey)
        cell(key("ESC") { escape() })
        root.addView(keyRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // nothing of the app sits under Android's own bars, the camera hole or the keyboard
        root.setOnApplyWindowInsetsListener { v, i ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            }
            i
        }
        setContentView(root)

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, st: Int, c: Int, a: Int) {
                if (!switching && !undoing) pendingRemoved = s.subSequence(st, st + c).toString()
            }
            override fun onTextChanged(s: CharSequence, st: Int, b: Int, c: Int) {
                if (switching) return
                if (undoing) { changed = true; return }
                val ins = s.subSequence(st, st + c).toString()
                if (ins == pendingRemoved) return
                if (ctrlOn && (ins.length == 1 || ins.length == pendingRemoved.length + 1 && ins.startsWith(pendingRemoved))) {
                    // CTRL + a letter from the keyboard: the letter is taken back out (a replaced selection is put back and selected again), then the command runs
                    ctrlOn = false; bar()
                    val was = pendingRemoved; val grew = ins.length == was.length + 1 && ins.startsWith(was)
                    val ch = ins.last().lowercaseChar()
                    ui.post {
                        switching = true
                        if (grew) apply(st + ins.length - 1, (st + ins.length).coerceAtMost(edit.text.length), "")
                        else { apply(st, (st + 1).coerceAtMost(edit.text.length), was); if (was.isNotEmpty()) edit.setSelection(st, (st + was.length).coerceAtMost(edit.text.length)) }
                        switching = false
                        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).restartInput(edit)
                        command(ch)
                    }
                    return
                }
                changed = true
                val d = doc(); val last = d.undo.lastOrNull()
                if (last != null && pendingRemoved.isEmpty() && last.removed.isEmpty() && ins.length == 1 && !ins[0].isWhitespace() && st == last.start + last.inserted.length) last.inserted += ins
                else { d.undo.add(Edit(st, pendingRemoved, ins)); if (d.undo.size > 500) d.undo.removeAt(0) }
                d.redo.clear()
            }
            override fun afterTextChanged(s: Editable) {
                if (!switching && speaker.playing) speaker.stop()   // v5: an edit moves the words: stop reading
                if (switching || !changed) return
                changed = false
                if (!doc().modified) { doc().modified = true; buildTabs() }
                bar()
                ui.removeCallbacks(refind); ui.postDelayed(refind, 250)
                ui.removeCallbacks(autosave); ui.postDelayed(autosave, 1000)
            }
        })

        restore()
        handle(intent)
        show(cur)
        setEditMode(editMode, false)
        showFind(findShown)
        AppUpdater.checkAtStart(this)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); keep(); handle(i); show(cur) }
    override fun onResume() { super.onResume(); AppUpdater.resume(this) }
    override fun onPause() { super.onPause(); store() }
    override fun onDestroy() { speaker.stop(); super.onDestroy() }
    override fun onStop() { super.onStop(); store() }

    // ---- the documents ----

    private fun newId() = System.currentTimeMillis().toString(36) + (docs.size + 1)

    private fun freeName(): String {
        var n = 1
        while (true) { val s = if (n == 1) "text" else "text $n"; if (docs.none { it.name == s }) return s; n++ }
    }

    private fun addDoc(name: String, uri: String?, text: String, modified: Boolean) {
        docs.add(Doc(newId(), name, uri, text, modified)); cur = docs.size - 1
    }

    /** What is on the screen goes back into its document. */
    private fun keep() {
        if (docs.isEmpty() || cur !in docs.indices) return
        val d = doc(); d.text = edit.text.toString(); d.sel = edit.selectionStart.coerceAtLeast(0); d.scroll = scroll.scrollY
    }

    private fun show(i: Int) {
        if (speaker.playing) speaker.stop()
        if (docs.isEmpty()) addDoc(freeName(), null, "", false)
        cur = i.coerceIn(0, docs.size - 1)
        val d = doc()
        switching = true; edit.loading = true
        edit.setText(d.text)
        edit.setSelection(d.sel.coerceIn(0, d.text.length))
        edit.loading = false; switching = false
        edit.setFont(fontSp)
        scroll.post { scroll.scrollTo(0, d.scroll) }
        titleView.text = d.name
        subView.text = d.uri?.let { Uri.decode(Uri.parse(it).lastPathSegment ?: it) } ?: "New file"
        buildTabs()
        bar()
        runFind(false)
    }

    /** The key row shows what is armed, what can be undone and whether the text is saved. */
    private fun bar() {
        if (docs.isEmpty() || cur !in docs.indices) return
        ctrlKey.setTextColor(if (ctrlOn) ACCENT else FG)
        shiftKey.setTextColor(if (edit.shiftOn) ACCENT else FG)
        undoKey.alpha = if (doc().undo.isEmpty()) 0.35f else 1f
        redoKey.alpha = if (doc().redo.isEmpty()) 0.35f else 1f
        saveDot.visibility = if (doc().modified) View.VISIBLE else View.INVISIBLE
    }

    private fun command(ch: Char) {
        when (ch) {
            'a' -> { edit.requestFocus(); edit.selectAll() }
            'c' -> edit.onTextContextMenuItem(android.R.id.copy)
            'x' -> edit.onTextContextMenuItem(android.R.id.cut)
            'v' -> edit.onTextContextMenuItem(android.R.id.pasteAsPlainText)
            'z' -> undo()
            'y' -> redo()
            's' -> save(false)
            'f' -> showFind(true)
            else -> toast("CTRL+${ch.uppercaseChar()} does nothing here")
        }
    }

    private fun escape() {
        ctrlOn = false; edit.shiftOn = false
        if (findShown) showFind(false)
        val p = edit.selectionEnd.coerceAtLeast(0); edit.setSelection(p)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
        bar()
    }

    private fun switchTo(i: Int) { if (i == cur) return; keep(); show(i) }

    private fun buildTabs() {
        tabsRow.removeAllViews()
        for ((i, d) in docs.withIndex()) {
            val tab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(if (i == cur) BG else TABS) }
            tab.addView(View(this).apply { setBackgroundColor(if (i == cur) ACCENT else 0) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, 0, 0); pressable(this, false) }
            row.addView(TextView(this).apply { text = "●"; textSize = 8f; setTextColor(if (d.modified) 0xFFF5C518.toInt() else 0) }, LinearLayout.LayoutParams(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_doc); setColorFilter(DIM) }, LinearLayout.LayoutParams(dp(18), dp(18)))
            row.addView(TextView(this).apply { text = d.name; setTextColor(FG); textSize = 15f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(180); minWidth = dp(64); setPadding(dp(10), 0, dp(6), 0) })
            row.addView(icon(R.drawable.ic_close, "Close ${d.name}", 40) { closeDoc(d) }.apply { setPadding(dp(11), dp(11), dp(11), dp(11)); scaleType = ImageView.ScaleType.FIT_CENTER })
            row.setOnClickListener { switchTo(docs.indexOf(d)) }
            row.setOnLongClickListener { rename(d); true }
            tab.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f))
            tabsRow.addView(tab, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (i == cur) tabsScroll.post { tabsScroll.smoothScrollTo(tab.left - dp(40), 0) }
        }
    }

    private fun rename(d: Doc) {
        val f = EditText(this).apply { setText(d.name); setSingleLine(true); selectAll() }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(f) }
        AlertDialog.Builder(this).setTitle("Name of this text").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val n = f.text.toString().trim()
                if (n.isNotEmpty() && n != d.name) {
                    d.name = n
                    if (d.uri != null) { d.uri = null; d.modified = true; toast("Renamed: Save writes a new file") }
                    if (d === doc()) { titleView.text = n; subView.text = if (d.uri == null) "New file" else subView.text }
                    buildTabs()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun closeDoc(d: Doc) {
        if (d === doc()) keep()
        fun drop() {
            val i = docs.indexOf(d); if (i < 0) return
            if (d !== doc()) keep()
            File(docDir, d.id + ".txt").delete()
            docs.removeAt(i)
            show(if (i < cur) cur - 1 else cur.coerceAtMost(docs.size - 1).coerceAtLeast(0))
        }
        if (d.modified && d.text.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle("Close \"${d.name}\"?").setMessage("It has changes that are not saved to a file.")
                .setPositiveButton("Save") { _, _ -> switchTo(docs.indexOf(d)); save(false) }
                .setNeutralButton("Close without saving") { _, _ -> drop() }
                .setNegativeButton("Cancel", null).show()
        } else drop()
    }

    // ---- files ----

    private fun handle(i: Intent?) {
        if (i == null) return
        when (i.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> i.data?.let { open(it) }
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val stream = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                val t = i.getStringExtra(Intent.EXTRA_TEXT)
                if (stream != null) open(stream) else if (t != null) addDoc(freeName(), null, t, true)
            }
        }
        i.action = Intent.ACTION_MAIN
    }

    private fun displayName(u: Uri): String {
        var n: String? = null
        runCatching {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) n = c.getString(0) }
        }
        return n ?: u.lastPathSegment?.substringAfterLast('/') ?: "text"
    }

    private fun open(u: Uri) {
        val known = docs.indexOfFirst { it.uri == u.toString() }
        if (known >= 0) { cur = known; return }
        try {
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                .onFailure { runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            val bytes = contentResolver.openInputStream(u)?.use { it.readBytes() } ?: throw Exception("no data")
            if (bytes.size > 4 * 1024 * 1024) { toast("This file is larger than 4 MB: not opened"); return }
            var t = String(bytes, Charsets.UTF_8)
            if (t.startsWith("﻿")) t = t.substring(1)
            addDoc(displayName(u), u.toString(), t.replace("\r\n", "\n"), false)
        } catch (e: Exception) { toast("Could not open: ${e.message}") }
    }

    private fun write(u: Uri, text: String): Boolean = try {
        (contentResolver.openOutputStream(u, "wt") ?: throw Exception("no stream")).use { it.write(text.toByteArray(Charsets.UTF_8)) }; true
    } catch (e: Exception) { false }

    private fun save(asNew: Boolean) {
        keep()
        val d = doc()
        if (!asNew && d.uri != null && write(Uri.parse(d.uri), d.text)) { d.modified = false; buildTabs(); bar(); toast("Saved"); return }
        saveAsId = d.id
        val name = if (d.name.contains('.')) d.name else d.name + ".txt"
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_TITLE, name), 2)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        val u = data?.data
        if (res != RESULT_OK || u == null) return
        if (req == 1) { keep(); open(u); show(cur) }
        if (req == 2) {
            val d = docs.firstOrNull { it.id == saveAsId } ?: return
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            if (write(u, d.text)) { d.uri = u.toString(); d.name = displayName(u); d.modified = false; show(docs.indexOf(d)); toast("Saved") } else toast("Could not save")
        }
    }

    // ---- menus ----

    private fun fileMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "New text"); m.menu.add(0, 2, 0, "Open file"); m.menu.add(0, 3, 0, "Save"); m.menu.add(0, 4, 0, "Save as")
        m.menu.add(0, 5, 0, "Rename"); m.menu.add(0, 6, 0, "Close this text"); m.menu.add(0, 7, 0, "Close all others")
        for ((i, d) in docs.withIndex()) m.menu.add(1, 100 + i, 0, (if (i == cur) "• " else "   ") + d.name)
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> { keep(); addDoc(freeName(), null, "", false); show(cur) }
                2 -> {
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 1)
                }
                3 -> save(false)
                4 -> save(true)
                5 -> rename(doc())
                6 -> closeDoc(doc())
                7 -> closeOthers()
                else -> if (it.itemId >= 100) switchTo(it.itemId - 100)
            }
            true
        }
        m.show()
    }

    private fun closeOthers() {
        keep()
        val keepDoc = doc()
        val unsaved = docs.count { it !== keepDoc && it.modified && it.text.isNotEmpty() }
        fun go() { docs.filter { it !== keepDoc }.forEach { File(docDir, it.id + ".txt").delete() }; docs.retainAll { it === keepDoc }; show(0) }
        if (unsaved > 0) AlertDialog.Builder(this).setTitle("Close all others?").setMessage("$unsaved of them have changes that are not saved to a file.")
            .setPositiveButton("Close them") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
        else go()
    }

    private fun moreMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        val items = listOf("Undo", "Redo", "Search and replace", "Go to line", "Select all", "Copy all", "Paste", "Share", "Text larger", "Text smaller", "About", "Read aloud", "Voice and key")
        for ((i, s) in items.withIndex()) m.menu.add(0, i, 0, s)
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                0 -> undo()
                1 -> redo()
                2 -> { showFind(true); findField.requestFocus(); (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(findField, 0) }
                3 -> goToLine()
                4 -> { edit.requestFocus(); edit.selectAll() }
                5 -> { edit.copyTrimmed(edit.text); toast("All copied") }
                6 -> if (locked()) Unit else { edit.requestFocus(); edit.onTextContextMenuItem(android.R.id.pasteAsPlainText) }
                7 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, edit.text.toString()), "Share"))
                8 -> font(1f)
                9 -> font(-1f)
                10 -> about()
                11 -> readAloud()
                12 -> voiceMenu(anchor)
            }
            true
        }
        m.show()
    }

    // ---- v5: read aloud (Marko, 11.12.2026: "use that code and add it this my server speech abilities") ----
    private fun voiceChoice() = prefs.getString("voice", "auto") ?: "auto"

    private fun readAloud() {
        if (speaker.playing) { speaker.stop(); return }
        val k = prefs.getString("voiceKey", "") ?: ""
        if (k.isEmpty()) { askKey { readAloud() }; return }
        speaker.key = k
        speaker.onWord = { w -> edit.spoken = w; edit.invalidate(); if (w != null) reveal(w.first) }
        speaker.onState = { s ->
            if (s == null) { speakKey.setImageResource(R.drawable.ic_speak); subView.text = doc().uri?.let { Uri.decode(Uri.parse(it).lastPathSegment ?: it) } ?: "New file" }
            else { speakKey.setImageResource(R.drawable.ic_stop); subView.text = s }
        }
        val t = edit.text.toString()
        val a = minOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0); val b = maxOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0)
        // a selection is read as it is; otherwise from the start of the cursor's row to the end (at the very end: from the top)
        val (from, to) = if (b > a) a to b else { val s = if (a >= t.length) 0 else edit.rowStart(TextLogic.lineOf(TextLogic.lineStarts(edit.text), a)); s to t.length }
        speaker.start(t, from, to, voiceChoice())
    }

    private fun voiceMenu(anchor: View) {
        val m = PopupMenu(this, anchor); val v = voiceChoice()
        m.menu.add(0, 1, 0, "Voice: Auto (Croatian letters = Gabrijela)").setCheckable(true).isChecked = v == "auto"
        m.menu.add(0, 2, 0, "Beatrice · English").setCheckable(true).isChecked = v == "en"
        m.menu.add(0, 3, 0, "Gabrijela · Hrvatski").setCheckable(true).isChecked = v == "hr"
        m.menu.add(0, 4, 0, "Voice server key…")
        m.setOnMenuItemClickListener {
            when (it.itemId) { 1 -> prefs.edit().putString("voice", "auto").apply(); 2 -> prefs.edit().putString("voice", "en").apply(); 3 -> prefs.edit().putString("voice", "hr").apply(); 4 -> askKey(null) }
            if (it.itemId in 1..3) toast(it.title.toString()); true
        }
        m.show()
    }

    private fun askKey(then: (() -> Unit)?) {
        val f = EditText(this).apply { hint = "Key from API / mantra_voice_vm.txt"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD; setText(prefs.getString("voiceKey", "")) }
        AlertDialog.Builder(this).setTitle("Voice server key").setMessage("Your own voice server (Beatrice, Gabrijela). The key stays only on this phone.")
            .setView(f).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> val k = f.text.toString().trim(); prefs.edit().putString("voiceKey", k).apply(); if (k.isNotEmpty()) then?.invoke() }
            .show()
    }

    private fun font(d: Float) { fontSp = (fontSp + d).coerceIn(9f, 30f); edit.setFont(fontSp); toast("Text size ${fontSp.toInt()}") }

    private fun about() {
        val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        AlertDialog.Builder(this).setTitle("Mantra Text Edit v$v")
            .setMessage("A free text editor. Open source under the MIT licence.\n\ngithub.com/markoboskoauroville/MANTRA_TEXT_EDIT\n\n© 2026 Mantra Productions")
            .setPositiveButton("OK", null)
            .setNeutralButton("Source") { _, _ -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/markoboskoauroville/MANTRA_TEXT_EDIT"))) } }
            .show()
    }

    private fun goToLine() {
        val f = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "1 to ${edit.rowCount()}"; setSingleLine(true) }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(f) }
        AlertDialog.Builder(this).setTitle("Go to line").setView(box).setPositiveButton("Go") { _, _ ->
            val n = f.text.toString().toIntOrNull() ?: return@setPositiveButton
            val row = (n - 1).coerceIn(0, edit.rowCount() - 1)
            edit.requestFocus(); edit.setSelection(edit.rowStart(row)); reveal(edit.rowStart(row))
        }.setNegativeButton("Cancel", null).show()
    }

    // ---- editing ----

    private fun locked(): Boolean { if (!editMode) toast("Read only: tap the pencil to edit"); return !editMode }

    private fun setEditMode(on: Boolean, say: Boolean) {
        editMode = on
        edit.locked = !on
        edit.showSoftInputOnFocus = on
        edit.isCursorVisible = on
        pencil.setColorFilter(if (on) ACCENT else DIM)
        if (!on) (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
        if (say) toast(if (on) "Editing" else "Read only")
    }

    private fun apply(start: Int, end: Int, with: String) {
        edit.loading = true
        edit.text.replace(start, end, with)
        edit.loading = false
    }

    private fun undo() {
        if (locked()) return
        val d = doc()
        if (d.undo.isEmpty()) { toast("Nothing to undo"); return }
        val e = d.undo.removeAt(d.undo.size - 1)
        undoing = true; apply(e.start, e.start + e.inserted.length, e.removed); undoing = false
        edit.setSelection((e.start + e.removed.length).coerceAtMost(edit.text.length)); d.redo.add(e); bar()
    }

    private fun redo() {
        if (locked()) return
        val d = doc()
        if (d.redo.isEmpty()) { toast("Nothing to redo"); return }
        val e = d.redo.removeAt(d.redo.size - 1)
        undoing = true; apply(e.start, e.start + e.removed.length, e.inserted); undoing = false
        edit.setSelection((e.start + e.inserted.length).coerceAtMost(edit.text.length)); d.undo.add(e); bar()
    }

    // ---- search ----

    private fun showFind(on: Boolean) {
        findShown = on
        findPanel.visibility = if (on) View.VISIBLE else View.GONE
        keyRow.visibility = if (on) View.GONE else View.VISIBLE
        fab.setImageResource(if (on) R.drawable.ic_close else R.drawable.ic_up)
        if (!on) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(findField.windowToken, 0)
            edit.matches = emptyList(); edit.current = -1; edit.invalidate()
        } else runFind(false)
    }

    private fun regex() = TextLogic.pattern(findField.text.toString(), optCase, optWord, optRegex)

    /** Finds everything; with [jump] the first hit from the cursor on is selected in the text and brought into view. */
    private fun runFind(jump: Boolean) {
        if (!findShown) return
        val ms = TextLogic.find(edit.text.toString(), regex())
        edit.matches = ms
        val at = edit.selectionStart.coerceAtLeast(0)
        if (ms.isEmpty()) edit.current = -1
        else if (jump) { val i = ms.indexOfFirst { it.first >= at }; go(if (i < 0) 0 else i); return }
        else edit.current = ms.indexOfFirst { it.first == edit.selectionStart && it.last + 1 == edit.selectionEnd }
        count(); edit.invalidate()
    }

    private fun count() { countView.text = if (edit.matches.isEmpty()) "0 of 0" else "${if (edit.current < 0) "-" else (edit.current + 1).toString()} of ${edit.matches.size}" }

    private fun go(i: Int) {
        val ms = edit.matches
        if (ms.isEmpty()) { count(); return }
        val k = ((i % ms.size) + ms.size) % ms.size
        edit.current = k
        val m = ms[k]
        edit.setSelection(m.first, (m.last + 1).coerceAtMost(edit.text.length))
        reveal(m.first)
        count(); edit.invalidate()
    }

    private fun step(d: Int) {
        if (edit.matches.isEmpty()) { runFind(true); return }
        if (edit.current < 0) {
            val at = edit.selectionStart.coerceAtLeast(0)
            val i = if (d > 0) edit.matches.indexOfFirst { it.first >= at } else edit.matches.indexOfLast { it.first < at }
            go(if (i < 0) (if (d > 0) 0 else edit.matches.size - 1) else i)
        } else go(edit.current + d)
    }

    private fun reveal(offset: Int) {
        edit.post {
            val l = edit.layout ?: return@post
            val y = l.getLineTop(l.getLineForOffset(offset.coerceIn(0, edit.text.length))) + edit.totalPaddingTop
            if (y < scroll.scrollY + dp(20) || y > scroll.scrollY + scroll.height - dp(80)) scroll.smoothScrollTo(0, (y - scroll.height / 3).coerceAtLeast(0))
        }
    }

    private fun findOptions(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Match case").setCheckable(true).isChecked = optCase
        m.menu.add(0, 2, 0, "Whole word").setCheckable(true).isChecked = optWord
        m.menu.add(0, 3, 0, "Regular expression").setCheckable(true).isChecked = optRegex
        m.setOnMenuItemClickListener {
            when (it.itemId) { 1 -> optCase = !optCase; 2 -> optWord = !optWord; 3 -> optRegex = !optRegex }
            runFind(true); true
        }
        m.show()
    }

    private fun replacement(found: String, r: Regex): String =
        if (optRegex) runCatching { r.replace(found, replField.text.toString()) }.getOrDefault(replField.text.toString()) else replField.text.toString()

    private fun replaceOne() {
        if (locked()) return
        val r = regex() ?: return
        if (edit.current < 0) { step(1); return }
        val m = edit.matches.getOrNull(edit.current) ?: return
        val with = replacement(edit.text.substring(m.first, m.last + 1), r)
        apply(m.first, m.last + 1, with)
        edit.setSelection(m.first + with.length)
        ui.removeCallbacks(refind); runFind(true)
    }

    private fun replaceAll() {
        if (locked()) return
        val r = regex() ?: return
        val n = edit.matches.size
        if (n == 0) { toast("Nothing found"); return }
        val t = edit.text.toString()
        val out = if (optRegex) runCatching { r.replace(t, replField.text.toString()) }.getOrNull() else r.replace(t, Regex.escapeReplacement(replField.text.toString()))
        if (out == null) { toast("The replacement is not valid"); return }
        apply(0, t.length, out)
        ui.removeCallbacks(refind); runFind(false)
        toast("$n replaced")
    }

    // ---- what is open survives a restart ----

    private fun store() {
        keep()
        val a = JSONArray()
        for (d in docs) {
            runCatching { File(docDir, d.id + ".txt").writeText(d.text) }
            a.put(JSONObject().put("id", d.id).put("name", d.name).put("uri", d.uri ?: JSONObject.NULL).put("modified", d.modified).put("sel", d.sel).put("scroll", d.scroll))
        }
        prefs.edit().putString("docs", a.toString()).putInt("cur", cur).putBoolean("edit", editMode).putFloat("font", fontSp).putBoolean("find2", findShown)
            .putBoolean("case", optCase).putBoolean("word", optWord).putBoolean("regex", optRegex)
            .putString("q", findField.text.toString()).putString("r", replField.text.toString()).apply()
    }

    private fun restore() {
        editMode = prefs.getBoolean("edit", true); fontSp = prefs.getFloat("font", 15f); findShown = prefs.getBoolean("find2", false)
        optCase = prefs.getBoolean("case", false); optWord = prefs.getBoolean("word", false); optRegex = prefs.getBoolean("regex", false)
        runCatching {
            val a = JSONArray(prefs.getString("docs", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i); val id = o.getString("id")
                val t = runCatching { File(docDir, "$id.txt").readText() }.getOrDefault("")
                docs.add(Doc(id, o.getString("name"), if (o.isNull("uri")) null else o.getString("uri"), t, o.optBoolean("modified"), o.optInt("sel"), o.optInt("scroll")))
            }
        }
        cur = prefs.getInt("cur", 0).coerceIn(0, (docs.size - 1).coerceAtLeast(0))
        findField.setText(prefs.getString("q", "")); replField.setText(prefs.getString("r", ""))
    }
}
