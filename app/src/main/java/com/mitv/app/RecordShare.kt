package com.mitv.app

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File

/** Compartir una grabación con otras apps (WhatsApp, Drive, Telegram, guardar en archivos…). */
object RecordShare {
    fun share(act: AppCompatActivity, r: Recording) {
        val f = File(r.file)
        if (!f.exists()) { Toast.makeText(act, "El archivo ya no existe", Toast.LENGTH_LONG).show(); return }
        try {
            val uri = FileProvider.getUriForFile(act, act.packageName + ".fileprovider", f)
            val mime = if (f.name.endsWith(".mp4")) "video/mp4" else "video/*"
            val send = Intent(Intent.ACTION_SEND)
                .setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, r.title)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            act.startActivity(Intent.createChooser(send, "Compartir \"${r.title}\" (${Recordings.gb(f.length())})"))
            if (act.isTv()) Toast.makeText(act, "Tip: en el TV es más fácil bajarla desde la página del celular (sección Grabaciones)", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(act, "No se pudo compartir. Probá bajarla desde la página del celular.", Toast.LENGTH_LONG).show()
        }
    }
}
