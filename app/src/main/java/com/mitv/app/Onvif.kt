package com.mitv.app

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Mover cámaras con ONVIF (Tapo: puerto 2020, mismo usuario y clave que la "Cuenta de la cámara").
 * Primero prueba el movimiento continuo (mover un ratito y frenar); si la cámara no lo acepta
 * (algunos firmwares nuevos), usa el movimiento relativo.
 */
object Onvif {
    private val client by lazy { Sources.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build() }

    private class Session(val ptzUrl: String, val profile: String, val clockOffset: Long, var continuous: Boolean = true)
    private val sessions = ConcurrentHashMap<String, Session>()

    class OnvifError(msg: String) : Exception(msg)

    /** pan / tilt entre -1 y 1. Bloquea: llamar fuera del hilo principal. */
    fun move(c: Cameras.Camera, pan: Float, tilt: Float, ms: Long = 450) {
        val s = session(c)
        if (s.continuous) {
            try {
                call(c, s, s.ptzUrl, """<tptz:ContinuousMove><tptz:ProfileToken>${s.profile}</tptz:ProfileToken><tptz:Velocity><tt:PanTilt x="$pan" y="$tilt"/></tptz:Velocity></tptz:ContinuousMove>""")
                Thread.sleep(ms)
                call(c, s, s.ptzUrl, """<tptz:Stop><tptz:ProfileToken>${s.profile}</tptz:ProfileToken><tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>false</tptz:Zoom></tptz:Stop>""")
                return
            } catch (e: OnvifError) {
                s.continuous = false   // probamos el relativo
            }
        }
        call(c, s, s.ptzUrl, """<tptz:RelativeMove><tptz:ProfileToken>${s.profile}</tptz:ProfileToken><tptz:Translation><tt:PanTilt x="${pan * 0.12f}" y="${tilt * 0.12f}"/></tptz:Translation></tptz:RelativeMove>""")
    }

    /** Posiciones guardadas en la cámara (las que se crean en la app Tapo). */
    fun presets(c: Cameras.Camera): List<Pair<String, String>> {
        val s = session(c)
        val xml = call(c, s, s.ptzUrl, "<tptz:GetPresets><tptz:ProfileToken>${s.profile}</tptz:ProfileToken></tptz:GetPresets>")
        return Regex("<[\\w:]*Preset[^>]*token=\"([^\"]+)\"[^>]*>(.*?)</[\\w:]*Preset>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { m ->
            val name = Regex("<[\\w:]*Name>([^<]*)<").find(m.groupValues[2])?.groupValues?.get(1)?.ifBlank { null }
            m.groupValues[1] to (name ?: "Posición ${m.groupValues[1]}")
        }.toList()
    }

    fun gotoPreset(c: Cameras.Camera, token: String) {
        val s = session(c)
        call(c, s, s.ptzUrl, "<tptz:GotoPreset><tptz:ProfileToken>${s.profile}</tptz:ProfileToken><tptz:PresetToken>$token</tptz:PresetToken></tptz:GotoPreset>")
    }

    fun forget(c: Cameras.Camera) { sessions.remove(c.id) }

    // ---------- Conexión ----------

    private fun base(c: Cameras.Camera) = "http://${c.host}:2020/onvif/device_service"

    private fun session(c: Cameras.Camera): Session = sessions[c.id] ?: run {
        if (c.host.isBlank()) throw OnvifError("Esta cámara se agregó con una dirección RTSP: no se puede mover desde MiTV")
        val offset = clockOffset(c)
        val tmp = Session(base(c), "", offset)
        val caps = call(c, tmp, base(c), """<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>""")
        fun xaddr(section: String) = Regex("<[\\w:]*$section>.*?<[\\w:]*XAddr>([^<]+)<", RegexOption.DOT_MATCHES_ALL).find(caps)?.groupValues?.get(1)
        val ptz = xaddr("PTZ") ?: throw OnvifError("Esta cámara no se puede mover")
        val media = xaddr("Media") ?: base(c)
        val profiles = call(c, tmp, fixHost(media, c), "<trt:GetProfiles/>")
        val token = Regex("Profiles[^>]*token=\"([^\"]+)\"").find(profiles)?.groupValues?.get(1) ?: "profile_1"
        Session(fixHost(ptz, c), token, offset).also { sessions[c.id] = it }
    }

    /** Algunas cámaras devuelven direcciones con otra IP o "localhost". */
    private fun fixHost(url: String, c: Cameras.Camera) = url.replace(Regex("^http://[^/:]+"), "http://${c.host}")

    /** La clave se firma con la hora: usamos la hora de la cámara para que no la rechace. */
    private fun clockOffset(c: Cameras.Camera): Long = try {
        val xml = post(base(c), envelope("", "<tds:GetSystemDateAndTime/>"))
        val utc = Regex("<[\\w:]*UTCDateTime>(.*?)</[\\w:]*UTCDateTime>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: ""
        fun n(tag: String) = Regex("<[\\w:]*$tag>(\\d+)<").find(utc)?.groupValues?.get(1)?.toInt()
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear(); set(n("Year")!!, n("Month")!! - 1, n("Day")!!, n("Hour")!!, n("Minute")!!, n("Second")!!)
        }
        cal.timeInMillis - System.currentTimeMillis()
    } catch (_: Exception) { 0L }

    private fun call(c: Cameras.Camera, s: Session, url: String, body: String): String {
        val xml = post(url, envelope(security(c, s.clockOffset), body))
        if (xml.contains(":Fault>") || xml.contains("<Fault>")) {
            val reason = Regex("<[\\w:]*Text[^>]*>([^<]+)<").find(xml)?.groupValues?.get(1)
            if (reason?.contains("authori", true) == true || xml.contains("NotAuthorized")) {
                sessions.remove(c.id)
                throw Exception("La cámara rechazó el usuario o la clave")
            }
            throw OnvifError(reason ?: "La cámara no aceptó la orden")
        }
        return xml
    }

    private fun post(url: String, envelope: String): String =
        client.newCall(Request.Builder().url(url)
            .post(envelope.toRequestBody("application/soap+xml; charset=utf-8".toMediaType())).build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (r.code == 401) throw Exception("La cámara rechazó el usuario o la clave")
            if (!r.isSuccessful && !body.contains("Fault")) throw Exception("La cámara respondió ${r.code}")
            body
        }

    private fun security(c: Cameras.Camera, offset: Long): String {
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(System.currentTimeMillis() + offset)
        val sha = MessageDigest.getInstance("SHA-1").digest(nonce + created.toByteArray() + c.pass.toByteArray())
        fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
        return """<s:Header><wsse:Security s:mustUnderstand="1" xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd" xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"><wsse:UsernameToken><wsse:Username>${esc(c.user)}</wsse:Username><wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">${b64(sha)}</wsse:Password><wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">${b64(nonce)}</wsse:Nonce><wsu:Created>$created</wsu:Created></wsse:UsernameToken></wsse:Security></s:Header>"""
    }

    private fun envelope(header: String, body: String) =
        """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema">$header<s:Body>$body</s:Body></s:Envelope>"""

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
