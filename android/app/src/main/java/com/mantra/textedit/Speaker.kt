package com.mantra.textedit

// v5 (Marko, 11.12.2026): read the text aloud with his own voice server on chromium-vm (https://tts.mantraproduction.org/speak):
// Beatrice (English, Speechify) or Gabrijela (Croatian, Edge). The text goes in paragraphs; the next one is fetched while this one
// plays; the word being said is reported with its exact offsets in the document, timed against the player's own clock.
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class Speaker(private val cache: File) {
    class Word(val a: Int, val b: Int, val s: Int, val e: Int)
    class Part(val start: Int, val text: String) { @Volatile var mp3: File? = null; @Volatile var words: List<Word> = emptyList(); @Volatile var error: String? = null; @Volatile var done = false; var info = "" }

    var key = ""
    var onWord: ((IntRange?) -> Unit)? = null      // the word in the document, null = nothing lit
    var onState: ((String?) -> Unit)? = null       // a status line; null when it stops
    private val ui = Handler(Looper.getMainLooper())
    private var parts = listOf<Part>()
    private var idx = 0
    private var player: MediaPlayer? = null
    private var run = 0                             // a new reading makes every older callback stale
    val playing get() = player != null || parts.isNotEmpty()

    companion object {
        const val URL_SPEAK = "https://tts.mantraproduction.org/speak"
        private val HR = Regex("[čćšžđČĆŠŽĐ]")
        fun langOf(t: String, choice: String) = when (choice) { "en", "hr" -> choice; else -> if (HR.containsMatchIn(t)) "hr" else "en" }

        /** Paragraphs of at most ~700 characters, cut at a sentence end where a paragraph is longer. Offsets stay those of the document. */
        fun split(text: String, from: Int): List<Part> {
            val out = ArrayList<Part>(); var i = from
            while (i < text.length) {
                while (i < text.length && text[i].isWhitespace()) i++
                if (i >= text.length) break
                var end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                if (end - i > 700) {
                    val win = text.substring(i, i + 700)
                    val cut = Regex("[.!?…](\\s)").findAll(win).lastOrNull()?.range?.first?.plus(1) ?: (win.lastIndexOf(' ').takeIf { it > 200 } ?: 700)
                    end = i + cut
                }
                val t = text.substring(i, end)
                if (t.any { it.isLetterOrDigit() }) out.add(Part(i, t))
                i = end
            }
            return out
        }

        /** Each word the server timed, found in the original text in order, so the red sits on its exact characters. */
        fun place(t: String, arr: JSONArray, base: Int): List<Word> {
            val out = ArrayList<Word>(); var at = 0
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k); var w = o.optString("w").trim(); if (w.isEmpty()) continue
                var a = t.indexOf(w, at, ignoreCase = true)
                if (a < 0) { w = w.trim { !it.isLetterOrDigit() }; if (w.isEmpty()) continue; a = t.indexOf(w, at, ignoreCase = true); if (a < 0) continue }
                out.add(Word(base + a, base + a + w.length, (o.getDouble("s") * 1000).toInt(), (o.getDouble("e") * 1000).toInt())); at = a + w.length
            }
            return out
        }
    }

    fun start(text: String, from: Int, to: Int, choice: String) {
        stop()
        val r = ++run
        parts = split(text.substring(0, to.coerceAtMost(text.length)), from)
        if (parts.isEmpty()) { onState?.invoke(null); return }
        idx = 0
        fetch(r, 0, choice); fetch(r, 1, choice)
        waitAndPlay(r, choice)
    }

    fun stop() {
        run++
        ui.removeCallbacksAndMessages(null)
        player?.run { runCatching { stop() }; release() }; player = null
        parts = emptyList()
        onWord?.invoke(null)
        onState?.invoke(null)
    }

    private fun fetch(r: Int, i: Int, choice: String) {
        val p = parts.getOrNull(i) ?: return
        if (p.done || p.mp3 != null) return
        thread {
            val t0 = System.currentTimeMillis()
            try {
                val lang = langOf(p.text, choice)
                val c = URL(URL_SPEAK).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 90000
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("X-Key", key); c.setRequestProperty("User-Agent", "MantraTextEdit")
                c.outputStream.use { it.write(JSONObject().put("text", p.text).put("lang", lang).toString().toByteArray()) }
                val code = c.responseCode
                val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                if (code != 200) { p.error = if (code == 401) "Voice server: wrong key (long press the speaker to set it)" else "Voice server answered $code"; p.done = true; return@thread }
                val j = JSONObject(body)
                val f = File(cache, "speak_${r}_$i.mp3"); f.writeBytes(Base64.decode(j.getString("audio"), Base64.DEFAULT))
                p.words = place(p.text, j.optJSONArray("words") ?: JSONArray(), p.start)
                p.info = "${if (j.optString("engine") == "beatrice") "Beatrice" else "Gabrijela"}${if (j.optBoolean("cached")) " · cache" else ""} · ${System.currentTimeMillis() - t0} ms"
                p.mp3 = f
            } catch (e: Exception) { p.error = "No answer from the voice server: ${e.message ?: e.javaClass.simpleName}" }
            p.done = true
        }
    }

    private fun waitAndPlay(r: Int, choice: String) {
        if (r != run) return
        val p = parts.getOrNull(idx) ?: run { stop(); return }
        if (!p.done) { onState?.invoke("Asking the voice server… ${idx + 1} of ${parts.size}"); ui.postDelayed({ waitAndPlay(r, choice) }, 80); return }
        p.error?.let { onState?.invoke(it); ui.postDelayed({ if (r == run) stop() }, 4000); return }
        val f = p.mp3 ?: run { stop(); return }
        fetch(r, idx + 1, choice)                                              // the one after the next, while this one plays
        val mp = MediaPlayer()
        try { mp.setDataSource(f.path); mp.prepare() } catch (e: Exception) { mp.release(); onState?.invoke("Could not play: ${e.message}"); return }
        player = mp
        mp.setOnCompletionListener { if (r != run) return@setOnCompletionListener; it.release(); player = null; f.delete(); idx++; onWord?.invoke(null); waitAndPlay(r, choice) }
        mp.start()
        onState?.invoke("${p.info} · ${idx + 1} of ${parts.size}")
        var lit = -2
        val frame = object : Runnable {
            override fun run() {
                if (r != run || player !== mp) return
                val ms = runCatching { mp.currentPosition }.getOrDefault(0)
                var k = -1
                for (i in p.words.indices) { if (p.words[i].s <= ms) k = i else break }
                if (k >= 0 && k == p.words.size - 1 && ms > p.words[k].e + 250) k = -1
                if (k != lit) { lit = k; onWord?.invoke(if (k >= 0) p.words[k].a until p.words[k].b else null) }
                ui.postDelayed(this, 16)
            }
        }
        ui.post(frame)
    }
}
