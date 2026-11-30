package com.mitv.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var liveMode = true
    private lateinit var sectionAdapter: SectionAdapter
    private lateinit var cardAdapter: CardAdapter
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var empty: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnLive: Button
    private lateinit var btnVod: Button
    private var sections: List<Section> = emptyList()
    private var current: Section? = null

    private val epgListener: () -> Unit = { if (liveMode) cardAdapter.notifyDataSetChanged() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        title = findViewById(R.id.category_title)
        status = findViewById(R.id.status)
        empty = findViewById(R.id.empty)
        progress = findViewById(R.id.progress)
        btnLive = findViewById(R.id.btn_mode_live)
        btnVod = findViewById(R.id.btn_mode_vod)

        cardAdapter = CardAdapter.standard(this) { showSection(current) }
        findViewById<RecyclerView>(R.id.cards).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 4)
            adapter = cardAdapter
        }

        sectionAdapter = SectionAdapter(
            onSelected = { showSection(it) },
            onAction = { onAction(it) },
        )
        findViewById<RecyclerView>(R.id.categories).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = sectionAdapter
        }

        btnLive.setOnClickListener { setMode(true) }
        btnVod.setOnClickListener { setMode(false) }
        findViewById<Button>(R.id.btn_lists).setOnClickListener {
            startActivity(Intent(this, PlaylistsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_reload).setOnClickListener { load(force = true) }
        findViewById<Button>(R.id.btn_update).setOnClickListener { Updater.check(this, silent = false) }

        // Confirmar antes de salir
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("¿Salir de MiTV?")
                    .setPositiveButton("Salir") { _, _ -> finish() }
                    .setNegativeButton("Cancelar", null)
                    .show()
                    .getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
            }
        })

        Epg.addListener(epgListener)
        if (savedInstanceState == null) Updater.check(this, silent = true)
        updateModeButtons()
    }

    override fun onDestroy() {
        Epg.removeListener(epgListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        load(force = false)
    }

    private fun load(force: Boolean) {
        progress.visibility = View.VISIBLE
        if (Library.isEmpty) status.text = getString(R.string.loading)
        lifecycleScope.launch {
            val changed = Library.load(this@MainActivity, force)
            progress.visibility = View.GONE
            if (changed && Library.errors.isNotEmpty()) {
                Toast.makeText(
                    this@MainActivity,
                    "No se pudo cargar:\n" + Library.errors.joinToString("\n"),
                    Toast.LENGTH_LONG
                ).show()
            }
            updateStatus()
            if (changed || sections.isEmpty()) buildSections() else showSection(current)
        }
    }

    private fun updateStatus() {
        val dup = if (Library.duplicatesRemoved > 0) " · ${Library.duplicatesRemoved} duplicados quitados" else ""
        status.text = "${Library.live.size} canales · ${Library.vod.size} pelis/episodios$dup\nv${BuildConfig.VERSION_NAME}"
    }

    private fun setMode(live: Boolean) {
        if (liveMode == live) return
        liveMode = live
        updateModeButtons()
        buildSections()
    }

    private fun updateModeButtons() {
        btnLive.isActivated = liveMode
        btnVod.isActivated = !liveMode
    }

    private fun buildSections() {
        val list = mutableListOf<Section>()
        if (liveMode) {
            list += Section("search", "🔍  Buscar canales", action = true)
            list += Section("guide", "📋  Guía de canales", action = true)
            list += Section("fav", "★  Favoritos")
            list += Section("all", "Todos los canales")
            Library.groups(Library.live).keys.forEach { list += Section("cat:$it", it) }
        } else {
            list += Section("search", "🔍  Buscar pelis y series", action = true)
            list += Section("continue", "▶  Seguir viendo")
            list += Section("fav", "★  Favoritos")
            Library.groups(Library.vod).keys.forEach { list += Section("cat:$it", it) }
        }
        sections = list
        // Arranca en Favoritos si hay, si no en la primera categoría
        val favCount = UserData.favorites(this, if (liveMode) Library.live else Library.vod).size
        val startId = when {
            favCount > 0 -> "fav"
            !liveMode && UserData.continueWatching(this).isNotEmpty() -> "continue"
            liveMode -> "all"
            else -> list.firstOrNull { it.id.startsWith("cat:") }?.id ?: "fav"
        }
        val idx = list.indexOfFirst { it.id == startId }.coerceAtLeast(0)
        sectionAdapter.submit(list, idx)
        showSection(list.getOrNull(idx))
    }

    private fun showSection(s: Section?) {
        current = s
        if (s == null) { cardAdapter.submit(emptyList()); return }
        val source = if (liveMode) Library.live else Library.vod
        val entries: List<MediaEntry>
        val emptyMsg: String
        when {
            s.id == "fav" -> {
                entries = UserData.favorites(this, source)
                emptyMsg = "Todavía no tenés favoritos.\n\nMantené apretado OK sobre un " +
                    (if (liveMode) "canal" else "título") + " para agregarlo."
            }
            s.id == "continue" -> {
                entries = UserData.continueWatching(this)
                emptyMsg = "Acá aparecen las películas y episodios que dejaste a la mitad."
            }
            s.id == "all" -> {
                entries = source
                emptyMsg = getString(R.string.empty)
            }
            s.id.startsWith("cat:") -> {
                entries = source.filter { it.group == s.id.removePrefix("cat:") }
                emptyMsg = ""
            }
            else -> return
        }
        title.text = s.label
        cardAdapter.submit(entries)
        val errs = if (Library.errors.isNotEmpty()) "\n\n⚠ No se pudo cargar:\n" + Library.errors.joinToString("\n") else ""
        empty.text = (if (Library.isEmpty) getString(R.string.empty) else emptyMsg) +
            (if (!liveMode && Library.vod.isEmpty()) "\n\nNo hay películas ni series cargadas. Agregá \"Películas y series clásicas (Internet Archive)\" en ☰ Mis listas → Listas sugeridas." else "") +
            errs
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun onAction(s: Section) {
        when (s.id) {
            "search" -> startActivity(
                Intent(this, SearchActivity::class.java).putExtra(SearchActivity.EXTRA_LIVE, liveMode)
            )
            "guide" -> startActivity(Intent(this, GuideActivity::class.java))
        }
    }
}
