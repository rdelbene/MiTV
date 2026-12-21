package com.mitv.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

/** Buscador único: canales, películas y series en filas separadas. */
class SearchActivity : BaseActivity() {

    companion object {
        const val EXTRA_QUERY = "query"
    }

    private val voice = Voice(this) { input.setText(it); input.setSelection(it.length); search() }

    private lateinit var input: EditText
    private lateinit var info: TextView
    private lateinit var results: RecyclerView
    private val adapter = RowsAdapter()
    private lateinit var f: TileFactory
    private val handler = Handler(Looper.getMainLooper())
    private val runSearch = Runnable { search() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        input = findViewById(R.id.search_input)
        info = findViewById(R.id.search_info)
        results = findViewById(R.id.search_results)
        results.layoutManager = LinearLayoutManager(this)
        results.adapter = adapter
        f = TileFactory(this) { search() }
        findViewById<android.view.View>(R.id.search_voice).setOnClickListener { voice.listen() }
        // Texto que viene de la búsqueda por voz o del buscador del sistema
        val incoming = intent.getStringExtra(EXTRA_QUERY)
            ?: if (intent.action == android.content.Intent.ACTION_SEARCH) intent.getStringExtra(android.app.SearchManager.QUERY) else null

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                // Ya no busca en cada letra: sólo limpia si se borró todo
                if (s.isNullOrBlank()) { adapter.submit(emptyList()); info.text = getString(R.string.search_hint_info) }
            }
        })
        findViewById<android.view.View>(R.id.search_go).setOnClickListener { go() }
        input.setOnEditorActionListener { _, actionId, event ->
            val done = actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (done && event?.action != KeyEvent.ACTION_UP) go()
            done
        }

        lifecycleScope.launch {
            if (Library.isEmpty) {
                info.text = getString(R.string.loading)
                Library.load(this@SearchActivity)
            }
            info.text = getString(R.string.search_hint_info)
            if (!incoming.isNullOrBlank()) {
                input.setText(incoming); search()
                results.post { results.requestFocus() }
            } else {
                input.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (input.text.isNotBlank()) search()
    }

    /** Buscar (botón o tecla de buscar del teclado): busca, cierra el teclado y pasa a los resultados. */
    private fun go() {
        if (input.text.isBlank()) { input.requestFocus(); return }
        search()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        results.post { results.requestFocus() }
    }

    private fun search() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) { adapter.submit(emptyList()); info.text = getString(R.string.search_hint_info); return }
        val channels = ChannelPrefs.apply(this, Health.filter(this, Parental.visible(this, Library.search(q, liveMode = true))))
        val movies = Parental.visible(this, Library.search(q, liveMode = false)).filter { it.kind == Kind.MOVIE }
        val shows = Library.searchShows(q).filter { !Parental.isHidden(this, it.category) }
        val rows = mutableListOf<Row>()
        val live = Library.visibleLive(this)
        val guide = Epg.search(q, live)
        if (channels.isNotEmpty()) rows += Row.Shelf("Canales (${channels.size})", channels.take(40).map { f.channel(it, channels) }, R.drawable.ic_live)
        if (guide.isNotEmpty()) rows += Row.Shelf("En la guía (${guide.size})", guide.map { (ch, p) -> guideTile(ch, p, live) }, R.drawable.ic_guide)
        if (movies.isNotEmpty()) rows += Row.Shelf("Películas (${movies.size})", movies.take(40).map { f.movie(it) }, R.drawable.ic_movie)
        if (shows.isNotEmpty()) rows += Row.Shelf("Series (${shows.size})", shows.take(40).map { f.show(it) }, R.drawable.ic_series)
        adapter.submit(rows)
        info.text = if (rows.isEmpty()) "No se encontró nada para \"$q\"." else
            "${channels.size + guide.size + movies.size + shows.size} resultados para \"$q\""
    }

    /** Un programa de la guía: si está en el aire lo abre; si no, ofrece recordar o grabar. */
    private fun guideTile(ch: MediaEntry, p: Programme, live: List<MediaEntry>): Tile {
        val now = System.currentTimeMillis()
        val airing = p.start <= now && p.stop > now
        return Tile(
            title = p.title,
            subtitle = Epg.whenLabel(p) + "  ·  " + ch.name,
            image = ch.logo,
            progress = if (airing) p.progress() else null,
            style = TileStyle.LANDSCAPE,
            onClick = {
                if (airing) Launcher.play(this, ch, live, 0)
                else {
                    val r = Reminders.Reminder(ch.key, ch.name, p.title, p.start)
                    val has = Reminders.has(this, r.channelKey, r.start)
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setCustomTitle(menuTitle(this, p.title, "${Epg.whenLabel(p)}  ·  ${ch.name}"))
                        .setItems(arrayOf(if (has) "Quitar recordatorio" else "Recordarme cuando empiece", "Programar grabación", "Ver el canal ahora")) { _, w ->
                            when (w) {
                                0 -> if (has) Reminders.remove(this, r) else {
                                    Reminders.add(this, r)
                                    android.widget.Toast.makeText(this, "Te aviso cuando empiece", android.widget.Toast.LENGTH_SHORT).show()
                                }
                                1 -> RecordUi.scheduleProgramme(this, ch, p)
                                2 -> Launcher.play(this, ch, live, 0)
                            }
                        }.show()
                }
            },
            onLongClick = { ChannelMenu.show(this, ch) { search() } },
        )
    }

    override fun onDestroy() {
        handler.removeCallbacks(runSearch)
        super.onDestroy()
    }
}
