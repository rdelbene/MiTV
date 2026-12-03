package com.mitv.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Otros equipos con MiTV abierta en la misma WiFi (se anuncian y se encuentran solos).
 * Sirve para "Ver en la tele" desde el celular y para pasar la configuración de un equipo a otro.
 */
object Lan {
    private const val TYPE = "_mitv._tcp."

    data class Device(val name: String, val host: String, val port: Int, val tv: Boolean) {
        val base get() = "http://$host:$port"
    }

    private var registration: NsdManager.RegistrationListener? = null
    @Volatile private var myName = ""

    fun deviceName(ctx: Context): String =
        Settings.Global.getString(ctx.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL

    private val client by lazy { Sources.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build() }

    // ---------- Anunciarse ----------

    fun register(ctx: Context, port: Int) {
        if (registration != null) return
        try {
            val nsd = ctx.applicationContext.getSystemService(NsdManager::class.java) ?: return
            val info = NsdServiceInfo().apply {
                serviceName = "MiTV · " + deviceName(ctx)
                serviceType = TYPE
                setPort(port)
                setAttribute("tv", if (ctx.isTv()) "1" else "0")
                setAttribute("name", deviceName(ctx))
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) { myName = i.serviceName }
                override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { registration = null }
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
            }
            registration = l
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (_: Exception) {
            registration = null
        }
    }

    fun unregister(ctx: Context) {
        val l = registration ?: return
        try { ctx.applicationContext.getSystemService(NsdManager::class.java)?.unregisterService(l) } catch (_: Exception) {}
        registration = null
    }

    // ---------- Buscar otros equipos ----------

    /** Busca durante unos segundos y devuelve los equipos encontrados (sin incluir este). */
    fun discover(ctx: Context, onResult: (List<Device>) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val nsd = ctx.applicationContext.getSystemService(NsdManager::class.java) ?: return onResult(emptyList())
        val found = LinkedHashMap<String, Device>()
        val pending = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var finished = false

        fun resolveNext() {
            if (resolving || finished) return
            val next = pending.removeFirstOrNull() ?: return
            resolving = true
            try {
                @Suppress("DEPRECATION")
                nsd.resolveService(next, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) { main.post { resolving = false; resolveNext() } }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        main.post {
                            @Suppress("DEPRECATION")
                            val host = i.host?.hostAddress
                            if (host != null && i.serviceName != myName) {
                                val attrs = i.attributes
                                val tv = attrs["tv"]?.let { String(it) } == "1"
                                val name = attrs["name"]?.let { String(it) } ?: i.serviceName.removePrefix("MiTV · ")
                                found[i.serviceName] = Device(name, host, i.port, tv)
                            }
                            resolving = false
                            resolveNext()
                        }
                    }
                })
            } catch (_: Exception) { resolving = false }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                main.post { if (i.serviceName != myName) { pending += i; resolveNext() } }
            }
        }
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) } catch (_: Exception) { return onResult(emptyList()) }
        main.postDelayed({
            finished = true
            try { nsd.stopServiceDiscovery(listener) } catch (_: Exception) {}
            onResult(found.values.toList())
        }, 4000)
    }

    /** Busca, deja elegir (si hay más de uno) y devuelve el equipo elegido. */
    fun pick(act: AppCompatActivity, title: String, onlyTv: Boolean, onPick: (Device) -> Unit) {
        val wait = AlertDialog.Builder(act).setCustomTitle(menuTitle(act, title, "Buscando equipos con MiTV abierta en esta WiFi…")).setCancelable(true).show()
        discover(act) { all ->
            if (!wait.isShowing) return@discover
            wait.dismiss()
            val list = if (onlyTv) all.filter { it.tv }.ifEmpty { all } else all
            when {
                list.isEmpty() -> AlertDialog.Builder(act)
                    .setCustomTitle(menuTitle(act, "No encontré otro equipo",
                        "Abrí MiTV en el otro equipo y fijate que esté en la misma WiFi. También podés escribir su dirección (la ves en su Mi MiTV)."))
                    .setPositiveButton("Escribir dirección") { _, _ -> manual(act, onPick) }
                    .setNegativeButton("Cerrar", null).show()
                list.size == 1 -> onPick(list[0])
                else -> AlertDialog.Builder(act).setTitle(title)
                    .setItems(list.map { (if (it.tv) "TV · " else "") + it.name }.toTypedArray()) { _, w -> onPick(list[w]) }
                    .show()
            }
        }
    }

    private fun manual(act: AppCompatActivity, onPick: (Device) -> Unit) {
        val input = android.widget.EditText(act).apply { hint = "http://192.168.0.20:8080"; setSingleLine() }
        AlertDialog.Builder(act).setTitle("Dirección del otro equipo").setView(input)
            .setPositiveButton("Conectar") { _, _ ->
                val t = input.text.toString().trim().removePrefix("http://").trimEnd('/')
                val host = t.substringBefore(':')
                val port = t.substringAfter(':', "8080").toIntOrNull() ?: 8080
                if (host.isNotBlank()) onPick(Device(host, host, port, true))
            }.setNegativeButton("Cancelar", null).show()
    }

    // ---------- Llamadas al otro equipo ----------

    fun get(d: Device, path: String): String =
        client.newCall(Request.Builder().url(d.base + path).build()).execute().use { r ->
            if (!r.isSuccessful) error("el otro equipo respondió ${r.code}")
            r.body?.string().orEmpty()
        }

    fun post(d: Device, path: String, json: JSONObject): JSONObject =
        client.newCall(Request.Builder().url(d.base + path)
            .post(json.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            val o = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
            if (!r.isSuccessful || !o.optBoolean("ok", false)) error(o.optString("error").ifBlank { "el otro equipo respondió ${r.code}" })
            o
        }

    // ---------- Ver en la tele ----------

    /** Manda lo que estás viendo a la tele, en el mismo punto. */
    fun sendToTv(act: AppCompatActivity, e: MediaEntry, positionMs: Long, onSent: () -> Unit) {
        if (e.url.startsWith("file:")) {
            Toast.makeText(act, "Las grabaciones del celular no se pueden mandar a la tele (están en este equipo).", Toast.LENGTH_LONG).show()
            return
        }
        pick(act, "Ver en la tele", onlyTv = true) { d ->
            act.lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching {
                        post(d, "/api/remote/open", JSONObject()
                            .put("url", e.url).put("name", e.name).put("logo", e.logo ?: "").put("group", e.group)
                            .put("tvg", e.tvgId ?: "").put("kind", e.kind.name).put("key", e.key).put("pos", positionMs))
                    }
                }
                r.onSuccess {
                    Toast.makeText(act, "Ahora se ve en ${d.name}", Toast.LENGTH_LONG).show()
                    onSent()
                }.onFailure {
                    Toast.makeText(act, "No se pudo: ${it.message}. ¿Está MiTV abierta en la tele?", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
