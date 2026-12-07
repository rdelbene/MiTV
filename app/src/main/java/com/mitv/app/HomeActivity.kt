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
import coil.load
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pantalla principal con barra de pestañas arriba:
 *   Inicio · TV en vivo · Películas · Series · Mi MiTV   (+ buscar y reloj)
 */
class HomeActivity : BaseActivity() {

    private lateinit var content: FrameLayout
    private lateinit var tabs: List<TextView>
    private lateinit var clock: TextView
    private lateinit var task: TextView
    private lateinit var backdrop: android.widget.ImageView
    private var backdropUrl: String? = null
    private val backdropApply = Runnable { applyBackdrop() }
    private var pendingBackdrop: String? = null

    // Protector de pantalla
    private lateinit var saver: View
    private lateinit var ssA: android.widget.ImageView
    private lateinit var ssB: android.widget.ImageView
    private var ssFront = true
    private var lastInput = System.currentTimeMillis()
    private var ssItems: List<Pair<String, String>> = emptyList()
    private var ssIndex = 0
    private val idleCheck = object : Runnable {
        override fun run() { checkIdle(); handler.postDelayed(this, 15_000) }
    }
    private val ssNext = object : Runnable {
        override fun run() { nextSaverImage(); handler.postDelayed(this, 9_000) }
    }
    private val pages = arrayOfNulls<Page>(6)
    private var currentTab = -1
    private val handler = Handler(Looper.getMainLooper())
    private var pendingTab: Runnable? = null
    /** Mientras vale true, pasar por una pestaña no la abre (al volver de otra pantalla). */
    private var tabGuardUntil = 0L
    private var redirecting = false
    private val tickClock = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            handler.postDelayed(this, 20_000)
        }
    }
    private val epgListener: () -> Unit = { pages.forEach { it?.onEpgChanged() } }
    private var recSig = ""
    private val recListener: () -> Unit = {
        val sig = Recordings.cached(this).filter { it.isActive }.joinToString { it.id + it.paused }
        if (sig != recSig) {
            recSig = sig
            pages.forEach { if (it is LivePage || it is HomePage) it.refresh(false) }
        }
    }
    private val voice = Voice(this) { Voice.handle(this, it) }

    /** Importar copia de seguridad desde un archivo (celular). */
    private val pickBackup = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("No se pudo leer el archivo")
                    Backup.restore(this@HomeActivity, text)
                }.getOrElse { it.message ?: "Error al restaurar" }
            }
            Toast.makeText(this@HomeActivity, msg, Toast.LENGTH_LONG).show()
            Library.load(this@HomeActivity, force = true)
            pages.forEach { it?.refresh(true) }
        }
    }

    /** Trae la configuración de otro equipo con MiTV en la misma WiFi. */
    fun pullConfig() {
        Lan.pick(this, "Traer configuración", onlyTv = false) { d ->
            AlertDialog.Builder(this)
                .setCustomTitle(menuTitle(this, "¿Traer la configuración de ${d.name}?",
                    "Reemplaza tus listas, favoritos, \"seguir viendo\", perfiles y ajustes por los de ese equipo."))
                .setPositiveButton("Traer") { _, _ ->
                    lifecycleScope.launch {
                        val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { Backup.restore(this@HomeActivity, Lan.get(d, "/api/backup")) }
                                .getOrElse { "No se pudo: ${it.message}" }
                        }
                        Toast.makeText(this@HomeActivity, msg, Toast.LENGTH_LONG).show()
                        Library.load(this@HomeActivity, force = true)
                        pages.forEach { it?.refresh(true) }
                    }
                }.setNegativeButton("Cancelar", null).show()
        }
    }

    /** Manda la configuración de este equipo a otro con MiTV en la misma WiFi. */
    fun pushConfig() {
        Lan.pick(this, "Enviar configuración", onlyTv = false) { d ->
            AlertDialog.Builder(this)
                .setCustomTitle(menuTitle(this, "¿Enviar tu configuración a ${d.name}?",
                    "En ese equipo se reemplazan las listas, favoritos, \"seguir viendo\", perfiles y ajustes por los de este."))
                .setPositiveButton("Enviar") { _, _ ->
                    lifecycleScope.launch {
                        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { Lan.post(d, "/api/restore", org.json.JSONObject().put("data", Backup.export(this@HomeActivity))) }
                        }
                        Toast.makeText(this@HomeActivity,
                            r.fold({ "Listo: ${d.name} ya tiene tu configuración" }, { "No se pudo: ${it.message}" }),
                            Toast.LENGTH_LONG).show()
                    }
                }.setNegativeButton("Cancelar", null).show()
        }
    }

    fun importBackup() {
        val own = {
            LocalFiles.browse(this, "Restaurar configuración", LocalFiles.BACKUP_EXT) { f ->
                lifecycleScope.launch {
                    val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { Backup.restore(this@HomeActivity, f.readText()) }.getOrElse { it.message ?: "Error al restaurar" }
                    }
                    Toast.makeText(this@HomeActivity, msg, Toast.LENGTH_LONG).show()
                    Library.load(this@HomeActivity, force = true)
                    pages.forEach { it?.refresh(true) }
                }
            }
        }
        if (!LocalFiles.systemPickerAvailable(this)) { own(); return }
        try { pickBackup.launch(arrayOf("application/json", "text/*", "*/*")) } catch (_: Exception) { own() }
    }

    fun exportBackup() {
        lifecycleScope.launch {
            val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                java.io.File(java.io.File(cacheDir, "backup").apply { mkdirs() }, Backup.fileName())
                    .apply { writeText(Backup.export(this@HomeActivity)) }
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(this@HomeActivity, "$packageName.fileprovider", file)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType("application/json")
                .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                startActivity(android.content.Intent.createChooser(send, "Guardar copia de MiTV"))
            } catch (_: Exception) {
                Toast.makeText(this@HomeActivity, "No hay apps para guardar el archivo", Toast.LENGTH_LONG).show()
            }
        }
    }
    /** Pósters nuevos o revisión de canales: actualiza el resumen; el resto se ve al volver a la pestaña. */
    private val statusListener: () -> Unit = {
        (pages[5] as? ProfilePage)?.refresh(false)
        updateTaskIndicator()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        content = findViewById(R.id.page_container)
        clock = findViewById(R.id.clock)
        task = findViewById(R.id.task_indicator)
        backdrop = findViewById(R.id.backdrop)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            backdrop.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(60f, 60f, android.graphics.Shader.TileMode.CLAMP))
        }
        saver = findViewById(R.id.screensaver)
        ssA = findViewById(R.id.ss_a)
        ssB = findViewById(R.id.ss_b)
        saver.setOnClickListener { hideSaver() }
        task.setOnClickListener { confirmStopTasks() }
        tabs = listOf(
            findViewById(R.id.tab_home),
            findViewById(R.id.tab_live),
            findViewById(R.id.tab_movies),
            findViewById(R.id.tab_series),
            findViewById(R.id.tab_rec),
            findViewById(R.id.tab_me),
        )
        tabs.forEachIndexed { i, tab ->
            // Con el control: pasar por la pestaña la abre; OK entra al contenido
            tab.setOnFocusChangeListener { _, has ->
                if (has && !redirecting && System.currentTimeMillis() > tabGuardUntil) {
                    pendingTab?.let { handler.removeCallbacks(it) }
                    val r = Runnable { showTab(i) }
                    pendingTab = r
                    handler.postDelayed(r, 220)
                }
            }
            tab.setOnClickListener { showTab(i); pages[i]?.focusContent() }
        }
        findViewById<View>(R.id.btn_search).setOnClickListener { TileFactory.startSearch(this) }

        // Al subir desde el contenido a la barra, el foco cae en la pestaña actual
        // (no en la que quede más cerca), así no se cambia de sección sin querer.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (new != null && new in tabs && old != null && old !in tabs &&
                old.id != R.id.btn_search && old.id != R.id.btn_voice && old.id != R.id.task_indicator &&
                old.id != R.id.profile_badge
            ) {
                val cur = tabs.getOrNull(currentTab)
                if (cur != null && new !== cur) {
                    redirecting = true
                    pendingTab?.let { handler.removeCallbacks(it) }
                    cur.requestFocus()
                    redirecting = false
                }
            }
        }
        findViewById<View>(R.id.btn_voice).setOnClickListener { voice.listen() }
        findViewById<TextView>(R.id.profile_badge).apply {
            val p = Profiles.active(this@HomeActivity)
            text = p.name.take(1).uppercase()
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(p.color); setStroke(5, 0xFFFFFFFF.toInt())
                })
                addState(intArrayOf(), android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(p.color)
                })
            }
            setOnClickListener { startActivity(android.content.Intent(this@HomeActivity, ProfilesActivity::class.java)) }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val focus = currentFocus
                if (focus != null && focus !in tabs && focus.id != R.id.btn_search) {
                    // Desde el contenido, Atrás vuelve a la barra de arriba
                    tabs.getOrNull(currentTab)?.requestFocus()
                } else confirmExit()
            }
        })

        ServerHub.start(this)   // página del celular: listas, ajustes y control remoto
        Recordings.fixInterrupted(this)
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
        // Volviendo del reproductor/ficha: no cambiar de pestaña por el foco que restaura el sistema
        tabGuardUntil = System.currentTimeMillis() + 1200
        handler.post(tickClock)
        recSig = Recordings.cached(this).filter { it.isActive }.joinToString { it.id + it.paused }
        Recordings.addListener(recListener)
        handler.removeCallbacks(idleCheck)
        handler.postDelayed(idleCheck, 15_000)
        handler.removeCallbacks(autoCheck)
        handler.postDelayed(autoCheck, 10 * 60_000)
        lastInput = System.currentTimeMillis()
        // Fondo dinámico: sólo para pósters de películas y series
        TileAdapter.onTileFocused = { t -> setBackdrop(if (t.style == TileStyle.POSTER) t.image else null) }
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
            maybeAutoRefresh()
        }
        pages.getOrNull(currentTab)?.onShow()
    }

    /** "⏳ Revisando canales 120/450 · ⏹" visible mientras hay tareas en segundo plano. */
    private fun updateTaskIndicator() {
        val text = when {
            Library.refreshing -> "Actualizando listas"
            Health.isRunning -> (if (Health.scope == Health.Scope.VOD) "Revisando pelis/series " else "Revisando canales ") + "${Health.checked}/${Health.total}"
            AltFinder.isRunning -> "Buscando señales"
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

    // ---------- Fondo dinámico ----------

    fun setBackdrop(url: String?) {
        pendingBackdrop = if (Look.backdrop(this)) url else null
        handler.removeCallbacks(backdropApply)
        handler.postDelayed(backdropApply, 350)   // espera a que el foco se asiente
    }

    private fun applyBackdrop() {
        val url = pendingBackdrop
        if (url == backdropUrl) return
        backdropUrl = url
        if (url == null) { backdrop.animate().alpha(0f).setDuration(400).start(); return }
        backdrop.load(url) {
            crossfade(500)
            listener(onSuccess = { _, _ -> backdrop.animate().alpha(0.55f).setDuration(500).start() })
        }
    }

    // ---------- Protector de pantalla ----------

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        lastInput = System.currentTimeMillis()
        if (saver.visibility == View.VISIBLE) {
            if (event.action == android.view.KeyEvent.ACTION_UP) hideSaver()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastInput = System.currentTimeMillis()
        if (saver.visibility == View.VISIBLE) {
            if (ev.action == android.view.MotionEvent.ACTION_UP) hideSaver()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun checkIdle() {
        val min = Look.screensaverMinutes(this)
        if (min <= 0 || saver.visibility == View.VISIBLE) return
        if (System.currentTimeMillis() - lastInput > min * 60_000L) showSaver()
    }

    private fun showSaver() {
        // Fondos y pósters de tus películas y series (o logos de canales si no hay)
        val items = (Library.shows.mapNotNull { s -> Meta.get(s.key)?.let { m -> (m.backdrop ?: m.poster)?.let { it to s.name } } } +
            Library.movies.take(400).mapNotNull { e -> Meta.get(e.key)?.let { m -> (m.backdrop ?: m.poster)?.let { it to e.name.substringBefore(" · ") } } })
            .shuffled()
        ssItems = items
        ssIndex = 0
        saver.alpha = 0f
        saver.visibility = View.VISIBLE
        saver.animate().alpha(1f).setDuration(800).start()
        pages.getOrNull(currentTab)?.onHide()
        handler.removeCallbacks(ssNext)
        handler.post(ssNext)
    }

    private fun nextSaverImage() {
        val now = Date()
        findViewById<TextView>(R.id.ss_clock).text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        findViewById<TextView>(R.id.ss_date).text =
            SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "AR")).format(now).replaceFirstChar { it.uppercase() }
        val title = findViewById<TextView>(R.id.ss_title)
        if (ssItems.isEmpty()) { title.text = ""; return }
        val (url, name) = ssItems[ssIndex % ssItems.size]
        ssIndex++
        val (incoming, outgoing) = if (ssFront) ssB to ssA else ssA to ssB
        ssFront = !ssFront
        incoming.scaleX = 1f; incoming.scaleY = 1f
        incoming.load(url) {
            listener(onSuccess = { _, _ ->
                incoming.animate().alpha(1f).setDuration(1500).start()
                outgoing.animate().alpha(0f).setDuration(1500).start()
                incoming.animate().scaleX(1.08f).scaleY(1.08f).setDuration(10_000).start()
                title.text = name
            })
        }
    }

    private fun hideSaver() {
        lastInput = System.currentTimeMillis()
        handler.removeCallbacks(ssNext)
        saver.animate().alpha(0f).setDuration(300).withEndAction { saver.visibility = View.GONE }.start()
        pages.getOrNull(currentTab)?.onShow()
    }

    override fun onPause() {
        Recordings.removeListener(recListener)
        handler.removeCallbacks(tickClock)
        handler.removeCallbacks(idleCheck)
        handler.removeCallbacks(autoCheck)
        handler.removeCallbacks(ssNext)
        TileAdapter.onTileFocused = null
        pages.getOrNull(currentTab)?.onHide()
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) ServerHub.stop(this)
        Epg.removeListener(epgListener)
        Meta.removeListener(statusListener)
        Health.removeListener(statusListener)
        AltFinder.removeListener(statusListener)
        pages.forEach { it?.onDestroy() }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** Botón de búsqueda del control (si lo tiene) → voz. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_SEARCH) { voice.listen(); return true }
        return super.onKeyDown(keyCode, event)
    }

    /** Actualización automática opcional: en segundo plano, sin cortar lo que estás viendo. */
    private val autoCheck = object : Runnable {
        override fun run() { maybeAutoRefresh(); handler.postDelayed(this, 10 * 60_000) }
    }

    private fun maybeAutoRefresh() {
        if (!Library.autoRefreshDue(this)) return
        lifecycleScope.launch {
            updateTaskIndicator()
            val t = Runnable { updateTaskIndicator() }
            handler.postDelayed(t, 300)
            val changed = Library.load(this@HomeActivity, force = true, background = true)
            updateTaskIndicator()
            if (changed) pages.forEach { it?.refresh(true) }
        }
    }

    fun reload() {
        lifecycleScope.launch {
            Toast.makeText(this@HomeActivity, "Actualizando listas…", Toast.LENGTH_SHORT).show()
            Library.load(this@HomeActivity, force = true, background = true)
            updateTaskIndicator()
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
    fun refreshHard() = pages.forEach { it?.refresh(true) }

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
        // Transición suave entre pestañas
        page.view.alpha = 0f
        page.view.translationY = 14 * resources.displayMetrics.density
        page.view.animate().alpha(1f).translationY(0f).setDuration(220).start()
        if (i == 1 || i >= 4) setBackdrop(null)
        page.onShow()
    }

    private fun createPage(i: Int): Page = when (i) {
        0 -> HomePage(this)
        1 -> LivePage(this)
        2 -> VodPage(this, series = false)
        3 -> VodPage(this, series = true)
        4 -> RecordingsPage(this)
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
