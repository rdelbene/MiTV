package com.mitv.app

import android.content.Context
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cámaras de seguridad (Tapo de TP-Link u otras con RTSP) que se ven como un canal más,
 * en la categoría "Cámaras". Funcionan dentro de la misma red WiFi que la cámara.
 *
 * Tapo: rtsp://usuario:clave@IP:554/stream1 (alta calidad) o /stream2 (estándar).
 * El usuario y la clave son la "Cuenta de la cámara" que se crea en la app Tapo
 * (Configuración de la cámara → Configuración avanzada → Cuenta de la cámara).
 */
object Cameras {
    const val GROUP = "Cámaras"
    private const val PREFS = "mitv_cameras"

    data class Camera(
        val id: String,
        val name: String,
        val host: String,
        val port: Int = 554,
        val user: String,
        val pass: String,
        val hd: Boolean = true,
        /** Dirección RTSP completa (para cámaras que no son Tapo); si está, se usa esta. */
        val custom: String = "",
    ) {
        fun url(hd: Boolean = this.hd): String {
            if (custom.isNotBlank()) return custom
            val auth = if (user.isNotBlank()) Uri.encode(user) + ":" + Uri.encode(pass) + "@" else ""
            return "rtsp://$auth$host:$port/" + if (hd) "stream1" else "stream2"
        }

        fun entry() = MediaEntry(
            name = name, urls = listOf(url(), url(!hd)).distinct(), logo = null,
            group = GROUP, tvgId = null, kind = Kind.LIVE, fixedKey = "cam:$id",
        )
    }

    @Volatile private var cache: List<Camera>? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Camera> = cache ?: try {
        val a = JSONArray(prefs(ctx).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Camera(o.getString("id"), o.getString("name"), o.optString("host"), o.optInt("port", 554),
                o.optString("user"), o.optString("pass"), o.optBoolean("hd", true), o.optString("custom"))
        }
    } catch (_: Exception) { emptyList() }.also { cache = it }

    private fun save(ctx: Context, list: List<Camera>) {
        val a = JSONArray()
        list.forEach { c ->
            a.put(JSONObject().put("id", c.id).put("name", c.name).put("host", c.host).put("port", c.port)
                .put("user", c.user).put("pass", c.pass).put("hd", c.hd).put("custom", c.custom))
        }
        prefs(ctx).edit().putString("list", a.toString()).apply()
        cache = list
    }

    /** Se olvida lo guardado en memoria (por ejemplo, al restaurar una copia). */
    fun reset() { cache = null }

    fun entries(ctx: Context): List<MediaEntry> = all(ctx).map { it.entry() }

    fun isCamera(url: String) = url.startsWith("rtsp://", ignoreCase = true) || url.startsWith("rtsps://", ignoreCase = true)

    /** En el mosaico se usa la calidad estándar: 4 cámaras en HD son demasiado para el equipo. */
    fun light(url: String) = if (isCamera(url)) url.replace("/stream1", "/stream2") else url

    /** Prepara el reproductor: RTSP por TCP (más estable en WiFi); lo demás, como siempre. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun setMedia(p: ExoPlayer, item: MediaItem, startPos: Long = 0) {
        val uri = item.localConfiguration?.uri?.toString().orEmpty()
        if (isCamera(uri)) {
            p.setMediaSource(
                RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(10_000).createMediaSource(item)
            )
        } else {
            p.setMediaItem(item, startPos)
        }
    }

    // ---------- Pantallas ----------

    fun menu(act: HomeActivity) {
        val list = all(act)
        val opts = mutableListOf<Pair<String, () -> Unit>>()
        list.forEach { c -> opts += "▸  ${c.name}" to { cameraMenu(act, c) } }
        opts += "+  Agregar cámara Tapo" to { edit(act, null) }
        opts += "+  Agregar otra cámara (dirección RTSP)" to { editCustom(act, null) }
        if (list.size >= 2) opts += "Ver todas a la vez (mosaico)" to { mosaic(act) }
        opts += "¿Cómo se configura una cámara Tapo?" to { help(act) }
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Cámaras", "Se ven en En vivo → Cámaras, como un canal más. Tienen que estar en la misma WiFi que este equipo."))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    fun mosaic(act: android.app.Activity) {
        val cams = entries(act)
        if (cams.isEmpty()) return
        MosaicActivity.open(act, cams.take(4), cams + Library.visibleLive(act).filter { it.group != GROUP })
    }

    private fun cameraMenu(act: HomeActivity, c: Camera) {
        val opts = listOf<Pair<String, () -> Unit>>(
            "Ver" to { Launcher.play(act, c.entry(), entries(act), 0L) },
            "Calidad: " + (if (c.hd) "alta (stream1)" else "estándar (stream2, menos datos)") to {
                update(act, c.copy(hd = !c.hd)); toast(act, "Calidad cambiada")
            },
            "Editar" to { if (c.custom.isNotBlank()) editCustom(act, c) else edit(act, c) },
            "Borrar" to {
                AlertDialog.Builder(act).setTitle("¿Borrar la cámara \"${c.name}\"?")
                    .setPositiveButton("Borrar") { _, _ -> save(act, all(act).filter { it.id != c.id }); act.refreshHard() }
                    .setNegativeButton("Cancelar", null).show()
            },
        )
        AlertDialog.Builder(act).setCustomTitle(menuTitle(act, c.name, if (c.custom.isNotBlank()) c.custom.replace(Regex("//[^@/]*@"), "//") else c.host))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    private fun update(act: HomeActivity, c: Camera) {
        Onvif.forget(c)
        val list = all(act)
        save(act, if (list.any { it.id == c.id }) list.map { if (it.id == c.id) c else it } else list + c)
        act.refreshHard()
    }

    private fun field(act: HomeActivity, hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(act).apply { this.hint = hint; setText(value); inputType = type; setSingleLine() }

    /** Alta / edición de una cámara Tapo: nombre, IP, usuario y clave de la cuenta de la cámara. */
    private fun edit(act: HomeActivity, c: Camera?) {
        val name = field(act, "Nombre (ej.: Living)", c?.name ?: "")
        val host = field(act, "Dirección IP (ej.: 192.168.0.45)", c?.host ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val user = field(act, "Usuario de la cámara", c?.user ?: "")
        val pass = field(act, "Clave de la cámara", c?.pass ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            listOf(name, host, user, pass).forEach { addView(it) }
        }
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, if (c == null) "Agregar cámara Tapo" else "Editar ${c.name}",
                "Usuario y clave: los de \"Cuenta de la cámara\" en la app Tapo (no tu cuenta de Tapo)."))
            .setView(box)
            .setPositiveButton("Guardar y ver") { _, _ ->
                val h = host.text.toString().trim().removePrefix("rtsp://").substringBefore('/')
                if (h.isBlank()) { toast(act, "Falta la dirección IP"); return@setPositiveButton }
                val cam = Camera(
                    id = c?.id ?: ("c" + System.currentTimeMillis().toString(36)),
                    name = name.text.toString().trim().ifBlank { "Cámara " + (all(act).size + 1) },
                    host = h.substringBefore(':'), port = h.substringAfter(':', "554").toIntOrNull() ?: 554,
                    user = user.text.toString().trim(), pass = pass.text.toString(), hd = c?.hd ?: true,
                )
                update(act, cam)
                Launcher.play(act, cam.entry(), entries(act), 0L)
            }
            .setNeutralButton("Ayuda") { _, _ -> help(act) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Cámaras de otras marcas: nombre y dirección RTSP completa. */
    private fun editCustom(act: HomeActivity, c: Camera?) {
        val name = field(act, "Nombre", c?.name ?: "")
        val url = field(act, "rtsp://usuario:clave@IP:554/…", c?.custom ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
            addView(name); addView(url)
        }
        AlertDialog.Builder(act).setTitle(if (c == null) "Agregar cámara" else "Editar ${c.name}")
            .setView(box)
            .setPositiveButton("Guardar y ver") { _, _ ->
                val u = url.text.toString().trim()
                if (!isCamera(u)) { toast(act, "La dirección tiene que empezar con rtsp://"); return@setPositiveButton }
                val cam = Camera(
                    id = c?.id ?: ("c" + System.currentTimeMillis().toString(36)),
                    name = name.text.toString().trim().ifBlank { "Cámara " + (all(act).size + 1) },
                    host = "", user = "", pass = "", custom = u,
                )
                update(act, cam)
                Launcher.play(act, cam.entry(), entries(act), 0L)
            }
            .setNegativeButton("Cancelar", null).show()
    }

    fun help(act: android.app.Activity) {
        AlertDialog.Builder(act)
            .setCustomTitle(menuTitle(act, "Cámara Tapo en MiTV",
                "1. En la app Tapo del celular, entrá a la cámara → ⚙ Configuración → Configuración avanzada → Cuenta de la cámara. " +
                    "Creá un usuario y una clave (de 6 a 32 caracteres). No son los de tu cuenta Tapo.\n\n" +
                    "2. En la misma configuración, en Información del dispositivo, anotá la dirección IP (ej.: 192.168.0.45).\n\n" +
                    "3. Acá: Agregar cámara Tapo → nombre, IP, usuario y clave.\n\n" +
                    "• Las cámaras a batería (C410, C420, C425 y similares) no permiten verse fuera de la app Tapo.\n" +
                    "• La tele y la cámara tienen que estar en la misma red WiFi.\n" +
                    "• Conviene fijar la IP de la cámara en el router, así no cambia."))
            .setPositiveButton("Entendido", null).show()
    }

    private fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
}
