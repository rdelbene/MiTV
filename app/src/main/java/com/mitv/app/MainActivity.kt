package com.mitv.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var cardAdapter: CardAdapter
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar

    private var groups: LinkedHashMap<String, List<MediaEntry>> = linkedMapOf()
    private var loadedSignature: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        title = findViewById(R.id.category_title)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)

        cardAdapter = CardAdapter { entry ->
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_URL, entry.url)
                    .putExtra(PlayerActivity.EXTRA_TITLE, entry.name)
            )
        }
        findViewById<RecyclerView>(R.id.cards).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 4)
            adapter = cardAdapter
        }

        categoryAdapter = CategoryAdapter { name -> showGroup(name) }
        findViewById<RecyclerView>(R.id.categories).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = categoryAdapter
        }

        findViewById<Button>(R.id.btn_lists).setOnClickListener {
            startActivity(Intent(this, PlaylistsActivity::class.java))
        }
        findViewById<Button>(R.id.btn_reload).setOnClickListener { load() }
        findViewById<Button>(R.id.btn_update).setOnClickListener { Updater.check(this, silent = false) }

        // Al abrir la app, avisa si hay una versión nueva
        if (savedInstanceState == null) Updater.check(this, silent = true)
    }

    override fun onResume() {
        super.onResume()
        // Recarga si cambiaste algo en "Mis listas"
        if (Sources.signature(this) != loadedSignature) load()
    }

    private fun load() {
        loadedSignature = Sources.signature(this)
        progress.visibility = View.VISIBLE
        status.text = getString(R.string.loading)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { Sources.loadAll(this@MainActivity) }
            progress.visibility = View.GONE

            groups = LinkedHashMap(result.entries.groupBy { it.group })
            categoryAdapter.submit(groups.keys.toList())
            status.text = getString(R.string.item_count, result.entries.size, groups.size) +
                "\nv" + BuildConfig.VERSION_NAME

            if (result.errors.isNotEmpty()) {
                Toast.makeText(
                    this@MainActivity,
                    "No se pudo cargar:\n" + result.errors.joinToString("\n"),
                    Toast.LENGTH_LONG
                ).show()
            }
            groups.keys.firstOrNull()?.let { showGroup(it) } ?: run {
                title.text = getString(R.string.empty)
                cardAdapter.submit(emptyList())
            }
        }
    }

    private fun showGroup(name: String) {
        title.text = name
        cardAdapter.submit(groups[name].orEmpty())
    }
}
