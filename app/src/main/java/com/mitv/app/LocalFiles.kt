package com.mitv.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import java.io.File

/**
 * Explorador de archivos propio: el Chromecast con Google TV no trae selector de archivos,
 * así que MiTV recorre las carpetas del equipo y los pendrives USB por su cuenta.
 */
object LocalFiles {

    val PLAYLIST_EXT = setOf("m3u", "m3u8", "txt")
    val BACKUP_EXT = setOf("json", "txt")

    /** ¿Hay un selector de archivos del sistema que funcione? (en el celular sí; en el Chromecast no) */
    fun systemPickerAvailable(ctx: Context): Boolean {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        val list = ctx.packageManager.queryIntentActivities(i, 0)
        // En Google TV suele existir un "selector" que sólo muestra un error: lo ignoramos en la tele
        return list.isNotEmpty() && !ctx.isTv()
    }

    // ---------- Permiso ----------

    fun hasAccess(ctx: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 30 -> Environment.isExternalStorageManager()
        else -> ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Pide acceso a los archivos. Devuelve false si no hay pantalla para darlo
     * (algunos Google TV la esconden): en ese caso se explica cómo hacerlo.
     */
    fun requestAccess(act: Activity) {
        if (Build.VERSION.SDK_INT < 30) {
            act.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 21)
            return
        }
        val tries = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${act.packageName}")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${act.packageName}")),
        )
        for (i in tries) {
            try { act.startActivity(i); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
        noSettingsHelp(act)
    }

    private fun noSettingsHelp(act: Activity) {
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Este equipo no muestra el permiso",
                "Podés darlo una sola vez desde una computadora con ADB:\n\n" +
                    "adb shell appops set --uid ${act.packageName} MANAGE_EXTERNAL_STORAGE allow\n\n" +
                    "O cargá la lista desde el celular con la página de MiTV (Mi MiTV → Listas)."))
            .setPositiveButton("Entendido", null).show()
    }

    // ---------- Lugares ----------

    data class Root(val label: String, val dir: File)

    fun roots(ctx: Context): List<Root> {
        val out = mutableListOf<Root>()
        val internal = Environment.getExternalStorageDirectory()
        listOf(Environment.DIRECTORY_DOWNLOADS to "Descargas", Environment.DIRECTORY_DOCUMENTS to "Documentos", Environment.DIRECTORY_MOVIES to "Películas")
            .forEach { (d, label) -> File(internal, d).takeIf { it.isDirectory }?.let { out += Root(label, it) } }
        out += Root("Almacenamiento interno (todo)", internal)
        // Pendrives USB y tarjetas
        if (Build.VERSION.SDK_INT >= 30) {
            ctx.getSystemService(StorageManager::class.java)?.storageVolumes?.forEach { v ->
                val dir = v.directory ?: return@forEach
                if (v.isPrimary) return@forEach
                out += Root("USB · " + (v.getDescription(ctx) ?: dir.name), dir)
            }
        } else {
            ctx.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { f ->
                val root = f.path.substringBefore("/Android/").let(::File)
                out += Root("USB · " + root.name, root)
            }
        }
        return out.distinctBy { it.dir.path }
    }

    // ---------- Explorador ----------

    /**
     * Muestra carpetas y archivos con extensión [exts]; al elegir uno llama [onPick].
     * Pide el permiso si hace falta.
     */
    fun browse(act: Activity, title: String, exts: Set<String>, onPick: (File) -> Unit) {
        if (!hasAccess(act)) {
            AlertDialog.Builder(act)
                .setCustomTitle(menuTitle(act, "Permiso para ver tus archivos",
                    "MiTV necesita permiso para leer las carpetas y los pendrives de este equipo. " +
                        "En la pantalla que se abre, activá \"Permitir acceso a todos los archivos\" y volvé con Atrás."))
                .setPositiveButton("Dar permiso") { _, _ -> requestAccess(act) }
                .setNeutralButton("Buscar igual") { _, _ -> showRoots(act, title, exts, onPick) }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }
        showRoots(act, title, exts, onPick)
    }

    private fun showRoots(act: Activity, title: String, exts: Set<String>, onPick: (File) -> Unit) {
        val roots = roots(act)
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, title, "Elegí dónde buscar  ·  se muestran archivos " + exts.joinToString(", ") { ".$it" }))
            .setItems(roots.map { "▸  " + it.label }.toTypedArray()) { _, w -> showDir(act, title, roots[w].dir, roots[w].dir, exts, onPick) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showDir(act: Activity, title: String, dir: File, top: File, exts: Set<String>, onPick: (File) -> Unit) {
        val all = dir.listFiles()?.filter { !it.name.startsWith(".") }.orEmpty()
        val folders = all.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val files = all.filter { it.isFile && it.extension.lowercase() in exts }.sortedByDescending { it.lastModified() }
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "↑  Volver" to {
            if (dir.path == top.path) showRoots(act, title, exts, onPick)
            else showDir(act, title, dir.parentFile ?: top, top, exts, onPick)
        }
        files.forEach { f -> items += "▶  ${f.name}   (${size(f.length())})" to { onPick(f) } }
        folders.forEach { d -> items += "▸  ${d.name}" to { showDir(act, title, d, top, exts, onPick) } }
        val sub = when {
            all.isEmpty() && dir.listFiles() == null && !hasAccess(act) -> "No hay permiso para ver esta carpeta"
            files.isEmpty() && folders.isEmpty() -> "Carpeta vacía (o sin archivos de lista)"
            else -> dir.path
        }
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, dir.name.ifBlank { title }, sub))
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun size(b: Long) = when {
        b >= 1 shl 20 -> "%.1f MB".format(b / 1048576.0)
        b >= 1024 -> "${b / 1024} KB"
        else -> "$b B"
    }
}
