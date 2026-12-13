package com.homedroid.cubebridge

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

/**
 * Finge ser uma bridge Philips Hue v1 na LAN:
 *  - SSDP (UDP 1900) responde às buscas da Echo
 *  - HTTP (porta 8283, redirecionada da 80 por iptables) serve /description.xml e a API /api/...
 * Expõe UMA "tomada" (On/off plug-in unit) cujo liga/desliga roda o comando root das preferências.
 */
class BridgeCore(private val ctx: android.content.Context, private val prefs: Prefs, val ip: String) {

    companion object {
        const val HTTP_PORT = 8283
        private const val USER = "cubebridge"
    }

    @Volatile private var running = false
    @Volatile private var lightOn = false
    private var server: ServerSocket? = null
    private var udp: MulticastSocket? = null

    fun start() {
        running = true
        thread(name = "cb-http", isDaemon = true) { runHttp() }
        thread(name = "cb-ssdp", isDaemon = true) { runSsdp() }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) {}
        try { udp?.close() } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ SSDP

    private fun runSsdp() {
        try {
            val s = MulticastSocket(null as SocketAddress?)
            s.reuseAddress = true
            s.bind(InetSocketAddress(1900))
            val group = InetAddress.getByName("239.255.255.250")
            val ni = try { NetworkInterface.getByName("wlan0") } catch (_: Exception) { null }
            if (ni != null) s.joinGroup(InetSocketAddress(group, 1900), ni) else s.joinGroup(group)
            udp = s
            AppLog.add("SSDP ouvindo na 1900")

            val buf = ByteArray(2048)
            while (running) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val msg = String(p.data, 0, p.length, Charsets.UTF_8)
                if (!msg.startsWith("M-SEARCH", ignoreCase = true)) continue
                val low = msg.lowercase()
                val wanted = low.contains("ssdp:all") ||
                    low.contains("upnp:rootdevice") ||
                    low.contains("device:basic:1")
                if (!wanted) continue
                if (low.contains("device:basic:1")) {
                    AppLog.add("busca SSDP de ${p.address.hostAddress}")
                }
                for (st in listOf("upnp:rootdevice", "urn:schemas-upnp-org:device:basic:1")) {
                    val resp = "HTTP/1.1 200 OK\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "EXT:\r\n" +
                        "CACHE-CONTROL: max-age=100\r\n" +
                        "LOCATION: http://$ip:80/description.xml\r\n" +
                        "SERVER: Linux/3.14.0 UPnP/1.0 IpBridge/1.26.0\r\n" +
                        "hue-bridgeid: ${prefs.bridgeId}\r\n" +
                        "ST: $st\r\n" +
                        "USN: uuid:2f402f80-da50-11e1-9b23-${prefs.mac12}::$st\r\n\r\n"
                    val bytes = resp.toByteArray(Charsets.UTF_8)
                    s.send(DatagramPacket(bytes, bytes.size, p.address, p.port))
                }
            }
        } catch (e: Exception) {
            if (running) AppLog.add("SSDP erro: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ HTTP

    private fun runHttp() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(HTTP_PORT))
            server = ss
            AppLog.add("HTTP ouvindo na $HTTP_PORT (80 redirecionada)")
            while (running) {
                val sock = ss.accept()
                thread(isDaemon = true) { handle(sock) }
            }
        } catch (e: Exception) {
            if (running) AppLog.add("HTTP erro: ${e.message}")
        }
    }

    private fun readLine(ins: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = ins.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 5000
            val ins = s.getInputStream()
            val out = s.getOutputStream()
            val reqLine = readLine(ins) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            var len = 0
            while (true) {
                val l = readLine(ins) ?: break
                if (l.isEmpty()) break
                val i = l.indexOf(':')
                if (i > 0 && l.substring(0, i).trim().equals("content-length", ignoreCase = true)) {
                    len = l.substring(i + 1).trim().toIntOrNull() ?: 0
                }
            }
            var body = ""
            if (len > 0) {
                val b = ByteArray(len)
                var n = 0
                while (n < len) {
                    val r = ins.read(b, n, len - n)
                    if (r < 0) break
                    n += r
                }
                body = String(b, 0, n, Charsets.UTF_8)
            }
            route(out, method, path, body)
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    private fun send(out: OutputStream, ctype: String, body: String, code: Int = 200) {
        val b = body.toByteArray(Charsets.UTF_8)
        val status = if (code == 200) "OK" else "Not Found"
        val head = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: $ctype\r\n" +
            "Content-Length: ${b.size}\r\n" +
            "Connection: close\r\n" +
            "Cache-Control: no-store\r\n" +
            "Access-Control-Allow-Origin: *\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(b)
        out.flush()
    }

    private fun js(o: Any) = o.toString().replace("\\/", "/")

    private fun route(out: OutputStream, method: String, path: String, body: String) {
        val ct = "application/json"
        if (path == "/description.xml") {
            send(out, "text/xml", descriptionXml())
            return
        }
        val segs = path.trim('/').split('/')
        if (segs[0] != "api") {
            send(out, "text/html", "<html><body>CubeBridge</body></html>", 404)
            return
        }
        // POST /api  -> "registrar" usuário (sempre aceita; sem botão de link)
        if (segs.size == 1) {
            send(out, ct, js(JSONArray().put(JSONObject().put("success", JSONObject().put("username", USER)))))
            return
        }
        if (segs[1] == "config") {
            send(out, ct, js(config()))
            return
        }
        val rest = segs.drop(2)
        if (rest.isEmpty()) {
            val all = JSONObject()
                .put("lights", JSONObject().put("1", light()))
                .put("groups", JSONObject())
                .put("config", config())
                .put("schedules", JSONObject())
                .put("scenes", JSONObject())
                .put("rules", JSONObject())
                .put("sensors", JSONObject())
                .put("resourcelinks", JSONObject())
            send(out, ct, js(all))
            return
        }
        when (rest[0]) {
            "lights" -> {
                if (rest.size == 1) {
                    send(out, ct, js(JSONObject().put("1", light())))
                } else if (rest.size == 2) {
                    if (rest[1] == "1") send(out, ct, js(light()))
                    else send(out, ct, js(errorArr("/lights/${rest[1]}", "resource not available")))
                } else if (rest.size == 3 && rest[2] == "state" && (method == "PUT" || method == "POST")) {
                    setState(out, rest[1], body)
                } else {
                    send(out, ct, "[]")
                }
            }
            "groups" -> {
                if (rest.size == 1) send(out, ct, "{}")
                else send(out, ct, js(group()))
            }
            "config" -> send(out, ct, js(config()))
            else -> send(out, ct, "{}")
        }
    }

    private fun errorArr(addr: String, desc: String): JSONArray =
        JSONArray().put(JSONObject().put("error", JSONObject().put("type", 3).put("address", addr).put("description", desc)))

    private fun setState(out: OutputStream, id: String, body: String) {
        val j = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
        AppLog.add("PUT /lights/$id/state $body")
        val res = JSONArray()
        if (j.has("on")) {
            val on = j.optBoolean("on")
            lightOn = on
            trigger(on)
            res.put(JSONObject().put("success", JSONObject().put("/lights/$id/state/on", on)))
        }
        val keys = j.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k != "on") {
                res.put(JSONObject().put("success", JSONObject().put("/lights/$id/state/$k", j.get(k))))
            }
        }
        send(out, "application/json", js(res))
    }

    @Volatile private var lastTrigger = 0L

    private fun trigger(on: Boolean) {
        val now = System.currentTimeMillis()
        val label = if (on) "LIGAR" else "DESLIGAR"
        synchronized(this) {
            val ago = now - lastTrigger
            if (ago < prefs.dedupeSec * 1000L) {
                AppLog.add("Alexa: $label IGNORADO (repetido, ${ago / 1000.0}s após o anterior)")
                return
            }
            lastTrigger = now
        }
        AppLog.add("Alexa: $label \"${prefs.name}\"")
        if (prefs.useBle) {
            BleWorker.press(ctx, prefs, on)
            return
        }
        thread(isDaemon = true) {
            val cmd = prefs.command.trim()
            if (cmd.isEmpty()) {
                AppLog.add("(nenhum comando configurado)")
                return@thread
            }
            val r = Shell.su("STATE=${if (on) "on" else "off"}; $cmd")
            AppLog.add("comando terminou" + if (r.isNotEmpty()) ": " + r.take(300) else "")
        }
    }

    // ------------------------------------------------------------------ JSON / XML

    private fun light(): JSONObject = JSONObject()
        .put("state", JSONObject().put("on", lightOn).put("reachable", true))
        .put("type", "On/off plug-in unit")
        .put("name", prefs.name)
        .put("modelid", "Plug 01")
        .put("manufacturername", "Openlight")
        .put("productname", "On/Off plug")
        .put("uniqueid", "${prefs.macColon}:00:01-0b")
        .put("swversion", "1.0")

    private fun group(): JSONObject = JSONObject()
        .put("name", "Group 0")
        .put("type", "LightGroup")
        .put("lights", JSONArray().put("1"))
        .put("state", JSONObject().put("all_on", lightOn).put("any_on", lightOn))
        .put("action", JSONObject().put("on", lightOn))

    private fun config(): JSONObject {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        val now = f.format(Date())
        return JSONObject()
            .put("name", "Philips hue")
            .put("zigbeechannel", 15)
            .put("bridgeid", prefs.bridgeId)
            .put("mac", prefs.macColon)
            .put("dhcp", true)
            .put("ipaddress", ip)
            .put("netmask", "255.255.255.0")
            .put("gateway", ip)
            .put("proxyaddress", "none")
            .put("proxyport", 0)
            .put("UTC", now)
            .put("localtime", now)
            .put("timezone", "America/Sao_Paulo")
            .put("modelid", "BSB002")
            .put("datastoreversion", "70")
            .put("swversion", "1935144040")
            .put("apiversion", "1.35.0")
            .put("linkbutton", true)
            .put("portalservices", false)
            .put("factorynew", false)
            .put("starterkitid", "")
            .put("whitelist", JSONObject().put(USER, JSONObject()
                .put("last use date", now)
                .put("create date", now)
                .put("name", "Alexa")))
    }

    private fun descriptionXml(): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n" +
            "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">\n" +
            "<specVersion><major>1</major><minor>0</minor></specVersion>\n" +
            "<URLBase>http://$ip:80/</URLBase>\n" +
            "<device>\n" +
            "<deviceType>urn:schemas-upnp-org:device:Basic:1</deviceType>\n" +
            "<friendlyName>Philips hue ($ip)</friendlyName>\n" +
            "<manufacturer>Royal Philips Electronics</manufacturer>\n" +
            "<manufacturerURL>http://www.philips.com</manufacturerURL>\n" +
            "<modelDescription>Philips hue Personal Wireless Lighting</modelDescription>\n" +
            "<modelName>Philips hue bridge 2012</modelName>\n" +
            "<modelNumber>929000226503</modelNumber>\n" +
            "<modelURL>http://www.meethue.com</modelURL>\n" +
            "<serialNumber>${prefs.mac12}</serialNumber>\n" +
            "<UDN>uuid:2f402f80-da50-11e1-9b23-${prefs.mac12}</UDN>\n" +
            "<presentationURL>index.html</presentationURL>\n" +
            "</device>\n" +
            "</root>\n"
}
