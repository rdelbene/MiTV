package com.mitv.app

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pantalla "Mis listas": agregar, importar, editar, activar/desactivar, ordenar y borrar. */
class PlaylistsActivity : BaseActivity() {

    private lateinit var adapter: PlaylistAdapter
    private lateinit var serverInfo: TextView
    private val serverListener: () -> Unit = { refresh() }

    private val pickFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importFromUri(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_playlists)

        serverInfo = findViewById(R.id.server_info)
        adapter = PlaylistAdapter { showOptions(it) }
        findViewById<RecyclerView>(R.id.playlists).apply {
            layoutManager = LinearLayoutManager(this@PlaylistsActivity)
            adapter = this@PlaylistsActivity.adapter
        }

        findViewById<Button>(R.id.btn_add_url).setOnClickListener { editDialog(null) }
        findViewById<Button>(R.id.btn_presets).setOnClickListener { presetsDialog() }
        findViewById<Button>(R.id.btn_epg).setOnClickListener { epgDialog() }
        findViewById<Button>(R.id.btn_xtream).setOnClickListener { xtreamDialog() }
        findViewById<Button>(R.id.btn_import).setOnClickListener { importFile() }
        refresh()
    }

    override fun onStart() {
        super.onStart()
        ServerHub.addListener(serverListener)
        if (ServerHub.start(this)) {
            val addr = ServerHub.address()
            serverInfo.text = if (addr != null)
                getString(R.string.server_on, addr)
            else
                getString(R.string.server_no_network)
        } else {
            serverInfo.text = getString(R.string.server_off)
        }
    }

    override fun onStop() {
        ServerHub.removeListener(serverListener)
        super.onStop()
    }

    private fun refresh() = adapter.submit(Sources.getPlaylists(this))

    // ---------- Diálogos ----------

    private fun showOptions(pl: Playlist) {
        val typeLabel = Sources.TYPES.firstOrNull { it.first == pl.type }?.second ?: "Automático"
        val options = mutableListOf(
            if (pl.enabled) "Desactivar" else "Activar",
            "Editar nombre / URL",
            "Tipo de contenido: $typeLabel",
            "Subir en la lista",
            "Borrar",
        )
        AlertDialog.Builder(this)
            .setTitle(pl.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> { Sources.toggle(this, pl.id); refresh() }
                    1 -> editDialog(pl)
                    2 -> typeDialog(pl)
                    3 -> { Sources.moveUp(this, pl.id); refresh() }
                    4 -> confirmDelete(pl)
                }
            }
            .show()
    }

    /** Para forzar si una lista es de canales, películas o series (si la detección automática falla). */
    private fun typeDialog(pl: Playlist) {
        val labels = Sources.TYPES.map { it.second }.toTypedArray()
        val checked = Sources.TYPES.indexOfFirst { it.first == pl.type }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("¿Qué tiene \"${pl.name}\"?")
            .setSingleChoiceItems(labels, checked) { d, which ->
                Sources.setType(this, pl.id, Sources.TYPES[which].first)
                refresh()
                d.dismiss()
            }
            .show()
    }

    /** Servicio Xtream Codes: servidor, usuario y contraseña. */
    private fun xtreamDialog() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun field(h: String, pass: Boolean = false) = EditText(this).apply {
            hint = h; setSingleLine()
            if (pass) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            box.addView(this)
        }
        val name = field("Nombre (opcional)")
        val server = field("Servidor, ej: http://servidor.com:8080")
        val user = field("Usuario")
        val pass = field("Contraseña", pass = true)
        AlertDialog.Builder(this)
            .setTitle("Agregar servicio Xtream Codes")
            .setView(box)
            .setPositiveButton("Agregar") { _, _ ->
                var srv = server.text.toString().trim()
                if (srv.isNotEmpty() && !srv.startsWith("http")) srv = "http://$srv"
                val acc = Xtream.Account(srv, user.text.toString().trim(), pass.text.toString())
                if (srv.isEmpty() || acc.user.isEmpty()) { toast("Completá servidor y usuario"); return@setPositiveButton }
                lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { Xtream.check(acc) } }
                    r.onSuccess {
                        Sources.addUrl(this@PlaylistsActivity, name.text.toString().ifBlank { "Xtream · ${acc.host}" }, Xtream.encode(acc))
                        refresh(); toast("Servicio agregado. Se carga al volver al inicio.")
                    }.onFailure { toast("No se pudo conectar: ${it.message}") }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** URLs de guías de programación XMLTV extra (además de las que traen las listas). */
    private fun epgDialog() {
        val input = EditText(this).apply {
            setText(Sources.getEpgUrls(this@PlaylistsActivity).joinToString("\n"))
            hint = "https://…/guia.xml.gz  (una por línea)"
            minLines = 3
            setPadding(48, 24, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Guía de programación (EPG)")
            .setMessage("Si tu lista ya trae guía se usa sola. Acá podés agregar otras (formato XMLTV), una por línea. También podés cargarlas desde el celular.")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                Sources.saveEpgUrls(this, input.text.toString())
                toast("Guardado. La guía se actualiza al volver a la pantalla principal.")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmDelete(pl: Playlist) {
        AlertDialog.Builder(this)
            .setTitle("¿Borrar \"${pl.name}\"?")
            .setPositiveButton("Borrar") { _, _ -> Sources.delete(this, pl.id); refresh() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** pl == null → agregar nueva. */
    private fun editDialog(pl: Playlist?) {
        val view = layoutInflater.inflate(R.layout.dialog_playlist, null)
        val name = view.findViewById<EditText>(R.id.input_name)
        val url = view.findViewById<EditText>(R.id.input_url)
        val urlEditable = pl == null || pl.url.startsWith("http")
        if (pl != null && Xtream.isXtream(pl.url)) { toast("Para cambiar los datos de Xtream, borrá el servicio y agregalo de nuevo") }
        if (pl != null) {
            name.setText(pl.name)
            url.setText(if (urlEditable) pl.url else pl.displayUrl)
        }
        url.isEnabled = urlEditable

        AlertDialog.Builder(this)
            .setTitle(if (pl == null) "Agregar lista por URL" else "Editar lista")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                val n = name.text.toString().trim()
                val u = url.text.toString().trim()
                if (urlEditable && !(u.startsWith("http://") || u.startsWith("https://"))) {
                    toast("La URL tiene que empezar con http:// o https://")
                    return@setPositiveButton
                }
                if (pl == null) Sources.addUrl(this, n, u)
                else Sources.update(this, pl.id, n.ifBlank { pl.name }, if (urlEditable) u else null)
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun presetsDialog() {
        val names = Sources.PRESETS.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Listas sugeridas")
            .setItems(names) { _, which ->
                val (n, u) = Sources.PRESETS[which]
                if (Sources.getPlaylists(this).any { it.url == u }) {
                    toast("Esa lista ya está agregada")
                } else {
                    Sources.addUrl(this, n, u)
                    refresh()
                    toast("Agregada: $n")
                }
            }
            .show()
    }

    // ---------- Importar archivo ----------

    private var waitingAccess = false

    /** En la tele: explorador propio (carpetas y pendrives). En el celular: también el selector del sistema. */
    private fun importFile() {
        val own = {
            waitingAccess = !LocalFiles.hasAccess(this)
            LocalFiles.browse(this, "Importar lista", LocalFiles.PLAYLIST_EXT) { importFromFile(it) }
        }
        if (!LocalFiles.systemPickerAvailable(this)) { own(); return }
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Importar lista")
            .setItems(arrayOf("Buscar en las carpetas de este equipo o un USB", "Usar el selector de archivos del sistema")) { _, w ->
                if (w == 0) own()
                else try { pickFile.launch(arrayOf("*/*")) } catch (_: ActivityNotFoundException) { own() }
            }.show()
    }

    override fun onResume() {
        super.onResume()
        // Volviendo de dar el permiso: seguir con la búsqueda
        if (waitingAccess && LocalFiles.hasAccess(this)) {
            waitingAccess = false
            LocalFiles.browse(this, "Importar lista", LocalFiles.PLAYLIST_EXT) { importFromFile(it) }
        }
    }

    private fun importFromFile(f: java.io.File) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (f.length() > 50L * 1024 * 1024) error("El archivo es demasiado grande")
                    val text = f.readText()
                    val count = M3uParser.parse(text).entries.size
                    if (count == 0) error("El archivo no parece una lista M3U válida")
                    Sources.addContent(this@PlaylistsActivity, f.nameWithoutExtension, text)
                    count
                }
            }
            result.onSuccess { toast("Importada \"${f.nameWithoutExtension}\" ($it títulos). Se carga al volver al inicio."); refresh() }
                .onFailure { toast(if (it is SecurityException) "Sin permiso para leer ese archivo" else it.message ?: "Error al importar") }
        }
    }

    private fun importFromUri(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("No se pudo leer el archivo")
                    val count = M3uParser.parse(text).entries.size
                    if (count == 0) error("El archivo no parece una lista M3U válida")
                    val name = displayName(uri)?.substringBeforeLast('.') ?: "Lista importada"
                    Sources.addContent(this@PlaylistsActivity, name, text)
                    count
                }
            }
            result.onSuccess { toast("Importada ($it títulos)"); refresh() }
                .onFailure { toast(it.message ?: "Error al importar") }
        }
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}

class PlaylistAdapter(
    private val onClick: (Playlist) -> Unit,
) : RecyclerView.Adapter<PlaylistAdapter.VH>() {

    private var items: List<Playlist> = emptyList()

    fun submit(list: List<Playlist>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.pl_name)
        val url: TextView = view.findViewById(R.id.pl_url)
        val stats: TextView = view.findViewById(R.id.pl_stats)
        val state: TextView = view.findViewById(R.id.pl_state)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_playlist, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val pl = items[position]
        holder.name.text = pl.name
        val type = Sources.TYPES.firstOrNull { it.first == pl.type && it.first != "auto" }?.second
        holder.url.text = pl.displayUrl + (type?.let { "  ·  $it" } ?: "")
        holder.state.text = if (pl.enabled) "● Activa" else "○ Desactivada"
        val st = if (pl.enabled) Library.stats[pl.id] else null
        holder.stats.text = st?.describe() ?: if (pl.enabled) "Se carga al volver al inicio" else ""
        holder.stats.setTextColor(if (st?.error != null) 0xFFFF8A80.toInt() else 0xFF7EE787.toInt())
        holder.itemView.alpha = if (pl.enabled) 1f else 0.55f
        holder.itemView.setOnClickListener { onClick(pl) }
    }
}
