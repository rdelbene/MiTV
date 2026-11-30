package com.mitv.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

/** Buscador de canales (EXTRA_LIVE = true) o de películas y series (false). */
class SearchActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_LIVE = "live"
    }

    private var liveMode = true
    private lateinit var input: EditText
    private lateinit var info: TextView
    private lateinit var results: RecyclerView
    private lateinit var adapter: CardAdapter
    private val handler = Handler(Looper.getMainLooper())
    private val runSearch = Runnable { search() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        liveMode = intent.getBooleanExtra(EXTRA_LIVE, true)

        input = findViewById(R.id.search_input)
        info = findViewById(R.id.search_info)
        results = findViewById(R.id.search_results)

        findViewById<TextView>(R.id.search_title).text =
            if (liveMode) "Buscar canales" else "Buscar películas y series"
        input.hint = if (liveMode) "Nombre del canal…" else "Título de la película o serie…"

        adapter = CardAdapter.standard(this) { adapter.notifyDataSetChanged() }
        results.layoutManager = GridLayoutManager(this, 5)
        results.adapter = adapter

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                handler.removeCallbacks(runSearch)
                handler.postDelayed(runSearch, 300)
            }
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val done = actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (done) {
                search()
                hideKeyboard()
                if (adapter.itemCount > 0) results.post { results.getChildAt(0)?.requestFocus() }
            }
            done
        }

        lifecycleScope.launch {
            if (Library.isEmpty) {
                info.text = getString(R.string.loading)
                Library.load(this@SearchActivity)
            }
            info.text = "Escribí para buscar (podés usar el micrófono del teclado)."
            input.requestFocus()
            showKeyboard()
        }
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged()   // por si cambió un favorito o el progreso
    }

    private fun search() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) {
            adapter.submit(emptyList()); info.text = ""; return
        }
        val list = Library.search(q, liveMode)
        adapter.submit(list)
        info.text = if (list.isEmpty()) "No se encontró nada para \"$q\"." else "${list.size} resultados"
        info.visibility = View.VISIBLE
    }

    private fun showKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
    }

    override fun onDestroy() {
        handler.removeCallbacks(runSearch)
        super.onDestroy()
    }
}
