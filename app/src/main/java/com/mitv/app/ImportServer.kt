package com.mitv.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Mini servidor web que corre mientras está abierta la pantalla "Mis listas".
 * Desde el celular (misma WiFi) entrás a http://IP-DEL-TV:8080 y cargás listas
 * por URL o subiendo un archivo .m3u, sin tener que escribir con el control remoto.
 */
class ImportServer(context: Context, private val onChange: () -> Unit) {

    private val ctx = context.applicationContext
    private var socket: ServerSocket? = null
    var port = 0
        private set

    fun start(): Boolean {
        for (p in 8080..8090) {
            try {
                socket = ServerSocket(p); port = p; break
            } catch (_: IOException) {
            }
        }
        val s = socket ?: return false
        thread(isDaemon = true, name = "mitv-import") {
            while (!s.isClosed) {
                val client = try { s.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) { handle(client) }
            }
        }
        return true
    }

    fun stop() {
        try { socket?.close() } catch (_: IOException) {}
        socket = null
    }

    fun address(): String? = localIp()?.let { "http://$it:$port" }

    private fun handle(c: Socket) {
        c.use {
            try {
                c.soTimeout = 30_000
                val input = BufferedInputStream(c.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val path = parts[1].substringBefore('?')

                var length = 0
                while (true) {
                    val h = readLine(input) ?: break
                    if (h.isEmpty()) break
                    if (h.startsWith("Content-Length:", ignoreCase = true)) {
                        length = h.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                if (length > MAX_BODY) {
                    json(c, 413, err("El archivo es demasiado grande (máx. 50 MB)")); return
                }
                val body = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(body, read, length - read)
                    if (n < 0) break
                    read += n
                }
                val text = String(body, 0, read, Charsets.UTF_8)

                when {
                    method == "GET" && path == "/" ->
                        send(c, 200, "text/html; charset=utf-8", PAGE.toByteArray())
                    method == "GET" && path == "/api/list" -> {
                        val arr = JSONArray()
                        Sources.getPlaylists(ctx).forEach {
                            arr.put(
                                JSONObject().put("id", it.id).put("name", it.name)
                                    .put("url", it.displayUrl).put("enabled", it.enabled)
                            )
                        }
                        send(c, 200, "application/json", arr.toString().toByteArray())
                    }
                    method == "POST" && path == "/api/add" -> {
                        val o = JSONObject(text)
                        val name = o.optString("name").trim()
                        val url = o.optString("url").trim()
                        val content = o.optString("content")
                        when {
                            content.isNotBlank() -> {
                                val count = M3uParser.parse(content).entries.size
                                if (count == 0) {
                                    json(c, 400, err("El archivo no parece una lista M3U válida")); return
                                }
                                Sources.addContent(ctx, name, content)
                                onChange()
                                json(c, 200, JSONObject().put("ok", true).put("count", count))
                            }
                            url.startsWith("http://") || url.startsWith("https://") -> {
                                Sources.addUrl(ctx, name, url)
                                onChange()
                                json(c, 200, JSONObject().put("ok", true))
                            }
                            else -> json(c, 400, err("Poné una URL que empiece con http:// o https://"))
                        }
                    }
                    method == "GET" && path == "/api/epg" ->
                        json(c, 200, JSONObject().put("ok", true).put("urls", Sources.getEpgUrls(ctx).joinToString("\n")))
                    method == "POST" && path == "/api/epg" -> {
                        Sources.saveEpgUrls(ctx, JSONObject(text).optString("urls")); onChange()
                        json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "GET" && path == "/api/remote/channels" -> {
                        val arr = JSONArray()
                        Library.visibleLive(ctx).forEachIndexed { i, e ->
                            arr.put(JSONObject().put("k", e.key).put("n", e.name)
                                .put("num", ChannelPrefs.number(ctx, e.key) ?: (i + 1))
                                .put("logo", e.logo ?: "").put("now", Epg.nowNext(e).first?.title ?: e.group)
                                .put("fav", UserData.isFav(ctx, e.key)))
                        }
                        send(c, 200, "application/json", arr.toString().toByteArray())
                    }
                    method == "GET" && path == "/api/remote/state" ->
                        json(c, 200, JSONObject().put("ok", true).put("now", Remote.nowPlaying()))
                    method == "POST" && path == "/api/remote/play" -> {
                        Remote.play(ctx, JSONObject(text).optString("k")); json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "POST" && path == "/api/remote/open" -> {
                        Remote.open(ctx, JSONObject(text)); json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "POST" && path == "/api/remote/cmd" -> {
                        Remote.command(ctx, JSONObject(text).optString("c")); json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "GET" && path == "/api/rec/list" -> {
                        val arr = JSONArray()
                        Recordings.all(ctx).filter { it.playable && !it.isScheduled }.forEach { r ->
                            arr.put(JSONObject().put("id", r.id).put("t", r.title)
                                .put("s", Recordings.gb(java.io.File(r.file).length()))
                                .put("d", RecAdapter.describe(r)).put("rec", r.isActive))
                        }
                        send(c, 200, "application/json", arr.toString().toByteArray())
                    }
                    method == "GET" && path == "/rec" -> {
                        val id = parts[1].substringAfter("id=", "").substringBefore('&')
                        val r = Recordings.get(ctx, id)
                        val f = r?.let { java.io.File(it.file) }
                        if (r == null || f == null || !f.exists()) send(c, 404, "text/plain", "No encontrada".toByteArray())
                        else sendFile(c, f, r.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim() + "." + f.extension)
                    }
                    method == "GET" && path == "/api/backup" ->
                        send(
                            c, 200, "application/json; charset=utf-8", Backup.export(ctx).toByteArray(),
                            "Content-Disposition: attachment; filename=\"${Backup.fileName()}\"\r\n"
                        )
                    method == "POST" && path == "/api/restore" -> {
                        val msg = Backup.restore(ctx, JSONObject(text).optString("data")); onChange()
                        json(c, 200, JSONObject().put("ok", true).put("msg", msg))
                    }
                    method == "GET" && path == "/api/tmdb" ->
                        json(c, 200, JSONObject().put("ok", true).put("key", Meta.tmdbKey(ctx)))
                    method == "POST" && path == "/api/tmdb" -> {
                        Meta.setTmdbKey(ctx, JSONObject(text).optString("key")); Meta.enrich(ctx); onChange()
                        json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "POST" && path == "/api/add-xtream" -> {
                        val o = JSONObject(text)
                        var srv = o.optString("server").trim()
                        if (srv.isNotEmpty() && !srv.startsWith("http")) srv = "http://$srv"
                        val acc = Xtream.Account(srv, o.optString("user").trim(), o.optString("pass"))
                        Xtream.check(acc)   // si falla, devuelve el error
                        Sources.addUrl(ctx, o.optString("name").ifBlank { "Xtream · ${acc.host}" }, Xtream.encode(acc))
                        onChange()
                        json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "POST" && path == "/api/toggle" -> {
                        Sources.toggle(ctx, JSONObject(text).optString("id")); onChange()
                        json(c, 200, JSONObject().put("ok", true))
                    }
                    method == "POST" && path == "/api/delete" -> {
                        Sources.delete(ctx, JSONObject(text).optString("id")); onChange()
                        json(c, 200, JSONObject().put("ok", true))
                    }
                    else -> send(c, 404, "text/plain", "No encontrado".toByteArray())
                }
            } catch (e: Exception) {
                try { json(c, 500, err(e.message ?: "Error")) } catch (_: Exception) {}
            }
        }
    }

    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)

    private fun json(c: Socket, code: Int, o: JSONObject) =
        send(c, code, "application/json", o.toString().toByteArray())

    private fun send(c: Socket, code: Int, type: String, data: ByteArray, extraHeaders: String = "") {
        val status = when (code) {
            200 -> "OK"; 400 -> "Bad Request"; 404 -> "Not Found"; 413 -> "Payload Too Large"
            else -> "Error"
        }
        val out = c.getOutputStream()
        out.write(
            ("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${data.size}\r\n" +
                "Cache-Control: no-store\r\n" + extraHeaders + "Connection: close\r\n\r\n").toByteArray()
        )
        out.write(data)
        out.flush()
    }

    /** Envía un archivo grande sin cargarlo en memoria (descarga de grabaciones). */
    private fun sendFile(c: Socket, f: java.io.File, name: String) {
        val out = c.getOutputStream()
        val enc = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${f.length()}\r\n" +
                "Content-Disposition: attachment; filename=\"grabacion.${f.extension}\"; filename*=UTF-8''$enc\r\n" +
                "Connection: close\r\n\r\n").toByteArray()
        )
        c.soTimeout = 0
        f.inputStream().use { it.copyTo(out, 256 * 1024) }
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 16_384) break
        }
        return buf.toString("ISO-8859-1")
    }

    companion object {
        private const val MAX_BODY = 50 * 1024 * 1024

        fun localIp(): String? = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }

        private val PAGE = """
<!doctype html><html lang="es"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>MiTV · Mis listas</title>
<style>
body{font-family:system-ui,sans-serif;background:#0f1115;color:#f2f4f8;margin:0 auto;padding:16px;max-width:640px}
h1{color:#4f8cff;margin:8px 0}h3{margin:0 0 8px}
section{background:#1c2028;border-radius:12px;padding:16px;margin:12px 0}
input{width:100%;box-sizing:border-box;padding:12px;margin:6px 0;border-radius:8px;border:1px solid #333;background:#0f1115;color:#fff;font-size:16px}
button{background:#4f8cff;color:#fff;border:0;border-radius:8px;padding:12px 16px;font-size:15px;margin-top:6px}
.pl{display:flex;justify-content:space-between;align-items:center;gap:8px;padding:10px 0;border-bottom:1px solid #2a3140}
.pl small{color:#9aa3b2;word-break:break-all}.off{opacity:.5}.del{background:#c0392b}.tg{background:#2a3140}
.btns{white-space:nowrap}#msg{color:#7ee787;min-height:1em}
.tabs{display:flex;gap:8px}.tabs button{flex:1}.pad{display:grid;grid-template-columns:1fr 1fr 1fr 1fr;gap:6px}
.ch{display:flex;align-items:center;gap:10px;padding:10px;border-bottom:1px solid #2a3140;cursor:pointer}
.ch img{width:52px;height:32px;object-fit:contain;background:#222a3a;border-radius:6px}.ch b{display:block}.ch small{color:#9aa3b2}
.num{color:#5e6878;width:28px;text-align:right}
</style></head><body>
<h1>MiTV</h1>
<div class="tabs"><button id="t1" onclick="tab(1)">Control remoto</button><button id="t2" class="tg" onclick="tab(2)">Listas y ajustes</button></div>
<p id="msg"></p>
<div id="ctl">
<section><h3>En la tele</h3><p id="now" style="color:#cfd6e2;margin:0 0 10px">…</p>
<div class="pad"><button onclick="cmd('down')">◀ Canal −</button><button onclick="cmd('pause')">Pausa</button><button onclick="cmd('up')">Canal + ▶</button><button class="tg" onclick="cmd('prev')">Anterior</button></div></section>
<section><h3>Canales</h3><input id="q" placeholder="Buscar canal…" oninput="render()"><label style="color:#9aa3b2"><input type="checkbox" id="onlyfav" onchange="render()" style="width:auto"> Sólo favoritos</label><div id="chs">Cargando…</div></section>
</div>
<div id="cfg" style="display:none">
<section><h3>Agregar por URL</h3>
<input id="n1" placeholder="Nombre (ej: Canales Argentina)">
<input id="u1" placeholder="https://.../lista.m3u" inputmode="url" autocapitalize="off">
<button onclick="addUrl()">Agregar</button></section>
<section><h3>Servicio Xtream Codes</h3>
<input id="xn" placeholder="Nombre (opcional)">
<input id="xs" placeholder="Servidor, ej: http://servidor.com:8080" autocapitalize="off" inputmode="url">
<input id="xu" placeholder="Usuario" autocapitalize="off">
<input id="xp" placeholder="Contraseña" type="password">
<button onclick="addXtream()">Agregar servicio</button></section>
<section><h3>Subir archivo .m3u desde el celular</h3>
<input id="n2" placeholder="Nombre (opcional)">
<input id="f2" type="file">
<button onclick="addFile()">Subir</button></section>
<section><h3>Listas cargadas</h3><div id="list">Cargando…</div></section>
<section><h3>Guía de programación (EPG)</h3>
<p style="color:#9aa3b2;margin:0">Opcional. URLs de guías XMLTV (.xml o .xml.gz), una por línea. Si tu lista ya trae guía no hace falta.</p>
<textarea id="epg" rows="3" style="width:100%;box-sizing:border-box;padding:12px;margin:6px 0;border-radius:8px;border:1px solid #333;background:#0f1115;color:#fff;font-size:15px"></textarea>
<button onclick="saveEpg()">Guardar guía</button></section>
<section><h3>Pósters y sinopsis (TMDB)</h3>
<p style="color:#9aa3b2;margin:0">Clave gratuita de themoviedb.org (Configuración → API). Sirve para pósters, sinopsis y puntaje de las películas.</p>
<input id="tmdb" placeholder="Clave de API de TMDB" autocapitalize="off">
<button onclick="saveTmdb()">Guardar clave</button></section>
<section><h3>Grabaciones</h3>
<p style="color:#9aa3b2;margin:0 0 6px">Tocá una para bajarla a este dispositivo.</p>
<div id="recs">Cargando…</div></section>
<section><h3>Copia de seguridad</h3>
<p style="color:#9aa3b2;margin:0">Guarda tus listas, favoritos, "seguir viendo", guías, clave de TMDB y control parental en un archivo.</p>
<button onclick="location.href='/api/backup'">Descargar copia</button>
<p style="color:#9aa3b2;margin:12px 0 0">Restaurar desde un archivo:</p>
<input id="rb" type="file">
<button onclick="restore()">Restaurar copia</button></section>
</div>
<script>
function $$(id){return document.getElementById(id)}
function msg(t){$$('msg').textContent=t}
function post(path,data){return fetch(path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data)}).then(function(r){return r.json()}).then(function(j){if(!j.ok)throw new Error(j.error||'Error');return j})}
function esc(s){var d=document.createElement('div');d.textContent=s;return d.innerHTML}
function load(){fetch('/api/list').then(function(r){return r.json()}).then(function(items){var h='';items.forEach(function(p){h+='<div class="pl'+(p.enabled?'':' off')+'"><div><b>'+esc(p.name)+'</b><br><small>'+esc(p.url)+'</small></div><div class="btns"><button class="tg" onclick="tg(\''+p.id+'\')">'+(p.enabled?'Desactivar':'Activar')+'</button> <button class="del" onclick="del(\''+p.id+'\')">Borrar</button></div></div>'});$$('list').innerHTML=h||'No hay listas.'})}
function addUrl(){post('/api/add',{name:$$('n1').value,url:$$('u1').value}).then(function(){msg('Lista agregada ✔');$$('n1').value='';$$('u1').value='';load()}).catch(function(e){msg(e.message)})}
function addFile(){var f=$$('f2').files[0];if(!f){msg('Elegí un archivo');return}msg('Subiendo…');var r=new FileReader();r.onload=function(){post('/api/add',{name:$$('n2').value||f.name.replace(/\.m3u8?$/i,''),content:r.result}).then(function(j){msg('Importada ✔ ('+j.count+' títulos)');$$('f2').value='';$$('n2').value='';load()}).catch(function(e){msg(e.message)})};r.readAsText(f)}
function tg(id){post('/api/toggle',{id:id}).then(load)}
function del(id){if(confirm('¿Borrar esta lista?'))post('/api/delete',{id:id}).then(load)}
function loadEpg(){fetch('/api/epg').then(function(r){return r.json()}).then(function(j){$$('epg').value=j.urls||''})}
function saveEpg(){post('/api/epg',{urls:$$('epg').value}).then(function(){msg('Guía guardada ✔')}).catch(function(e){msg(e.message)})}
function loadTmdb(){fetch('/api/tmdb').then(function(r){return r.json()}).then(function(j){$$('tmdb').value=j.key||''})}
function saveTmdb(){post('/api/tmdb',{key:$$('tmdb').value}).then(function(){msg('Clave guardada ✔ Buscando pósters…')}).catch(function(e){msg(e.message)})}
function restore(){var f=$$('rb').files[0];if(!f){msg('Elegí el archivo de la copia');return}if(!confirm('Esto reemplaza tus listas, favoritos y ajustes actuales. ¿Seguir?'))return;var r=new FileReader();r.onload=function(){post('/api/restore',{data:r.result}).then(function(j){msg(j.msg);load();loadEpg();loadTmdb()}).catch(function(e){msg(e.message)})};r.readAsText(f)}
function addXtream(){msg('Conectando…');post('/api/add-xtream',{name:$$('xn').value,server:$$('xs').value,user:$$('xu').value,pass:$$('xp').value}).then(function(){msg('Servicio agregado ✔');$$('xp').value='';load()}).catch(function(e){msg(e.message)})}
function recs(){fetch('/api/rec/list').then(function(r){return r.json()}).then(function(a){var h='';a.forEach(function(x){h+='<div class="pl"><div><b>'+esc(x.t)+'</b><br><small>'+esc(x.d)+'</small></div><div class="btns">'+(x.rec?'<small>grabando…</small>':'<a href="/rec?id='+x.id+'"><button>Bajar '+esc(x.s)+'</button></a>')+'</div></div>'});$$('recs').innerHTML=h||'No hay grabaciones.'})}
recs();
var CH=[];
function tab(n){$$('ctl').style.display=n==1?'':'none';$$('cfg').style.display=n==2?'':'none';$$('t1').className=n==1?'':'tg';$$('t2').className=n==2?'':'tg'}
function cmd(c){post('/api/remote/cmd',{c:c}).then(state)}
function play(k){post('/api/remote/play',{k:k}).then(function(){setTimeout(state,800)})}
function state(){fetch('/api/remote/state').then(function(r){return r.json()}).then(function(j){$$('now').textContent=j.now})}
function chans(){fetch('/api/remote/channels').then(function(r){return r.json()}).then(function(a){CH=a;render()})}
function render(){var q=$$('q').value.toLowerCase(),f=$$('onlyfav').checked,h='';CH.forEach(function(c){if(f&&!c.fav)return;if(q&&c.n.toLowerCase().indexOf(q)<0)return;h+='<div class="ch" onclick="play(\''+c.k.replace(/'/g,"\\'")+'\')"><span class="num">'+c.num+'</span>'+(c.logo?'<img src="'+esc(c.logo)+'">':'')+'<div><b>'+(c.fav?'★ ':'')+esc(c.n)+'</b><small>'+esc(c.now)+'</small></div></div>'});$$('chs').innerHTML=h||'Sin canales.'}
chans();state();setInterval(state,4000);
load();loadEpg();loadTmdb();
</script></body></html>
""".trimIndent()
    }
}
