package com.mitv.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pantalla principal con barra de pestañas arriba:
 *   Inicio · TV en vivo · Películas · Series · Mi MiTV   (+ buscar y reloj)
 */
class HomeActivity : AppCompatActivity() {

    private lateinit var content: FrameLayout
    private lateinit var tabs: List<TextView>
    private lateinit var clock: TextView
    private lateinit var task: TextView
    private val pages = arrayOfNulls<Page>(5)
    private var currentTab = -1
    private val handler = Handler(Looper.getMainLooper())
    private var pendingTab: Runnable? = null
    private val tickClock = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            handler.postDelayed(this, 20_000)
        }
    }
    private val epgListener: () -> Unit = { pages.forEach { it?.onEpgChanged() } }
    /** Pósters nuevos o revisión de canales: actualiza el resumen; el resto se ve al volver a la pestaña. */
    private val statusListener: () -> Unit = {
        (pages[4] as? ProfilePage)?.refresh(false)
        updateTaskIndicator()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        content = findViewById(R.id.page_container)
        clock = findViewById(R.id.clock)
        task = findViewById(R.id.task_indicator)
        task.setOnClickListener { confirmStopTasks() }
        tabs = listOf(
            findViewById(R.id.tab_home),
            findViewById(R.id.tab_live),
            findViewById(R.id.tab_movies),
            findViewById(R.id.tab_series),
            findViewById(R.id.tab_me),
        )
        tabs.forEachIndexed { i, tab ->
            // Con el control: pasar por la pestaña la abre; OK entra al contenido
            tab.setOnFocusChangeListener { _, has ->
                if (has) {
                    pendingTab?.let { handler.removeCallbacks(it) }
                    val r = Runnable { showTab(i) }
                    pendingTab = r
                    handler.postDelayed(r, 220)
                }
            }
            tab.setOnClickListener { showTab(i); pages[i]?.focusContent() }
        }
        findViewById<View>(R.id.btn_search).setOnClickListener { TileFactory.startSearch(this) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val focus = currentFocus
                if (focus != null && focus !in tabs && focus.id != R.id.btn_search) {
                    // Desde el contenido, Atrás vuelve a la barra de arriba
                    tabs.getOrNull(currentTab)?.requestFocus()
                } else confirmExit()
            }
        })

        Epg.addListener(epgListener)
        Meta.addListener(statusListener)
        Health.addListener(statusListener)
        AltFinder.addListener(statusListener)
        if (savedInstanceState == null) Updater.check(this, silent = true)
        showTab(0)
        tabs[0].requestFocus()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tickClock)
        updateTaskIndicator()
        lifecycleScope.launch {
            val changed = Library.load(this@HomeActivity)
            if (changed && Library.errors.isNotEmpty()) {
                Toast.makeText(
                    this@HomeActivity,
                    "No se pudo cargar:\n" + Library.errors.joinToString("\n"),
                    Toast.LENGTH_LONG
                ).show()
            }
            pages.forEach { it?.refresh(changed) }
        }
        pages.getOrNull(currentTab)?.onShow()
    }

    /** "⏳ Revisando canales 120/450 · ⏹" visible mientras hay tareas en segundo plano. */
    private fun updateTaskIndicator() {
        val text = when {
            Health.isRunning -> "⏳ Revisando canales ${Health.checked}/${Health.total}  ⏹"
            AltFinder.isRunning -> "⏳ Buscando señales  ⏹"
            else -> null
        }
        task.text = text
        task.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun confirmStopTasks() {
        AlertDialog.Builder(this)
            .setTitle("¿Detener la tarea en segundo plano?")
            .setPositiveButton("Detener") { _, _ ->
                if (Health.isRunning) Health.cancel()
                if (AltFinder.isRunning) AltFinder.cancel()
                Toast.makeText(this, "Detenido", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Seguir", null)
            .show()
    }

    override fun onPause() {
        handler.removeCallbacks(tickClock)
        pages.getOrNull(currentTab)?.onHide()
        super.onPause()
    }

    override fun onDestroy() {
        Epg.removeListener(epgListener)
        Meta.removeListener(statusListener)
        Health.removeListener(statusListener)
        AltFinder.removeListener(statusListener)
        pages.forEach { it?.onDestroy() }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    fun reload() {
        lifecycleScope.launch {
            Toast.makeText(this@HomeActivity, "Recargando listas…", Toast.LENGTH_SHORT).show()
            Library.load(this@HomeActivity, force = true)
            pages.forEach { it?.refresh(true) }
            Toast.makeText(
                this@HomeActivity,
                if (Library.errors.isEmpty()) "Listas actualizadas" else "Errores: " + Library.errors.joinToString("; "),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Refresca todas las pestañas (favoritos, control parental…). */
    fun refreshAll() = pages.forEach { it?.refresh(false) }

    fun openTab(i: Int, category: String? = null) {
        showTab(i)
        tabs[i].requestFocus()
        if (category != null) (pages[i] as? VodPage)?.selectCategory(category)
        pages[i]?.focusContent()
    }

    private fun showTab(i: Int) {
        if (i == currentTab) return
        pages.getOrNull(currentTab)?.onHide()
        currentTab = i
        tabs.forEachIndexed { idx, t -> t.isActivated = idx == i }
        val page = pages[i] ?: createPage(i).also { pages[i] = it }
        content.removeAllViews()
        content.addView(page.view)
        page.onShow()
    }

    private fun createPage(i: Int): Page = when (i) {
        0 -> HomePage(this)
        1 -> LivePage(this)
        2 -> VodPage(this, series = false)
        3 -> VodPage(this, series = true)
        else -> ProfilePage(this)
    }

    private fun confirmExit() {
        AlertDialog.Builder(this)
            .setTitle("¿Salir de MiTV?")
            .setPositiveButton("Salir") { _, _ -> finish() }
            .setNegativeButton("Cancelar", null)
            .show()
            .getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }
}

/** Una pestaña de la pantalla principal. */
abstract class Page(val act: HomeActivity) {
    abstract val view: View
    open fun onShow() {}
    open fun onHide() {}
    /** changed = las listas se recargaron. */
    open fun refresh(changed: Boolean) {}
    open fun onEpgChanged() {}
    open fun onDestroy() {}
    open fun focusContent() { view.requestFocus() }
}
