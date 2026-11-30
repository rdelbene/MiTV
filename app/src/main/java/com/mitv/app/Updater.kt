package com.mitv.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * Busca la última versión publicada en GitHub Releases y la instala encima
 * de la actual (sin desinstalar: todas las versiones se firman con la misma clave).
 */
object Updater {

    private const val BASE =
        "https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest/download/"

    private fun latestVersion(): Int? {
        val req = Request.Builder().url(BASE + "version.txt?t=" + System.currentTimeMillis()).build()
        return Sources.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()?.trim()?.toIntOrNull()
        }
    }

    private fun download(act: AppCompatActivity): File {
        val dir = File(act.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "MiTV.apk")
        val req = Request.Builder().url(BASE + "MiTV.apk").build()
        Sources.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("Respuesta vacía")
            file.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        return file
    }

    /** silent = true: sólo avisa si hay una versión nueva (se usa al abrir la app). */
    fun check(act: AppCompatActivity, silent: Boolean) {
        act.lifecycleScope.launch {
            val latest = withContext(Dispatchers.IO) { runCatching { latestVersion() }.getOrNull() }
            if (act.isFinishing) return@launch
            when {
                latest == null ->
                    if (!silent) toast(act, "No se pudo buscar actualizaciones. ¿Hay internet?")
                latest <= BuildConfig.VERSION_CODE ->
                    if (!silent) toast(act, "Ya tenés la última versión (v${BuildConfig.VERSION_NAME})")
                else -> AlertDialog.Builder(act)
                    .setTitle("Nueva versión disponible")
                    .setMessage(
                        "Instalada: v${BuildConfig.VERSION_NAME}\nNueva: v1.$latest\n\n" +
                            "¿Descargar e instalar ahora? Tus listas se conservan."
                    )
                    .setPositiveButton("Actualizar") { _, _ -> downloadAndInstall(act) }
                    .setNegativeButton("Después", null)
                    .show()
            }
        }
    }

    private fun downloadAndInstall(act: AppCompatActivity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !act.packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(act)
                .setTitle("Falta un permiso")
                .setMessage(
                    "Para actualizarse sola, MiTV necesita permiso para instalar apps.\n\n" +
                        "En la pantalla que se abre, activalo y después volvé y tocá " +
                        "\"Buscar actualización\" otra vez."
                )
                .setPositiveButton("Abrir ajustes") { _, _ ->
                    try {
                        act.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + act.packageName)
                            )
                        )
                    } catch (_: Exception) {
                        toast(act, "Activá 'Fuentes desconocidas' para MiTV en Ajustes → Apps → Seguridad")
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }

        val progress = AlertDialog.Builder(act)
            .setTitle("Descargando actualización…")
            .setMessage("Esperá unos segundos.")
            .setCancelable(false)
            .show()

        act.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { download(act) } }
            progress.dismiss()
            result.onSuccess { file ->
                val uri = FileProvider.getUriForFile(act, act.packageName + ".fileprovider", file)
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    act.startActivity(intent)
                } catch (e: Exception) {
                    toast(act, "No se pudo abrir el instalador: ${e.message}")
                }
            }.onFailure {
                toast(act, "Falló la descarga: ${it.message}")
            }
        }
    }

    private fun toast(act: AppCompatActivity, msg: String) =
        Toast.makeText(act, msg, Toast.LENGTH_LONG).show()
}
