package com.homedroid.cubebridge

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * Procura a local_key (e o uuid) do Cube nos dados do app Smart Life, via root.
 * Só lê; não altera nada no app.
 */
object KeyFinder {
    private val R_KEY = Regex("(?i)local_?key[^A-Za-z0-9]{1,8}([A-Za-z0-9]{16})")
    private val R_UUID = Regex("(?i)uuid[^A-Za-z0-9]{1,8}([A-Za-z0-9]{16})")
    private val R_ID = Regex("[A-Za-z0-9]{20,22}")

    private class State {
        var files = 0
        var idFiles = 0
        var snips = 0
        var weakLogged = 0
        val keys = LinkedHashSet<String>()
        val uuids = LinkedHashSet<String>()
        val otherKeys = LinkedHashSet<String>()
    }

    private const val SCRIPT = """
find @DIRS@ -type f 2>/dev/null > /data/local/tmp/cb_list
while IFS= read -r f; do
  case "§f" in */cache/*|*/code_cache/*|*/app_webview/*|*/lib/*|*.so|*.apk|*.png|*.jpg|*.webp|*.mp4|*.jar|*.dex) continue;; esac
  s=§(stat -c %s "§f" 2>/dev/null)
  [ -z "§s" ] && continue
  [ "§s" -gt 4194304 ] && continue
  [ "§s" -lt 16 ] && continue
  printf '\n@@F %s %s\n' "§s" "§f"
  cat "§f" 2>/dev/null
done < /data/local/tmp/cb_list
printf '\n@@END\n'
"""

    fun run(prefs: Prefs, onDone: () -> Unit) {
        thread(isDaemon = true, name = "cb-keyfinder") {
            try {
                scan(prefs)
            } catch (e: Exception) {
                AppLog.add("keyfinder erro: ${e.javaClass.simpleName}: ${e.message}")
            }
            onDone()
        }
    }

    private fun scan(prefs: Prefs) {
        val devId = prefs.devId.trim()
        val pk = Shell.su("pm list packages | grep -i -E 'tuya|smartlife|thingclips'")
        val pkgs = pk.lines()
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() && !it.contains(' ') && !it.startsWith("erro") }
        if (pkgs.isEmpty()) {
            AppLog.add("keyfinder: Smart Life não encontrado (root ok?) resp=${pk.take(80)}")
            return
        }
        AppLog.add("keyfinder: pacotes ${pkgs.joinToString()}")
        AppLog.add(if (devId.isEmpty()) "keyfinder: sem device_id, listando qualquer localKey" else "keyfinder: procurando $devId")

        val dirs = pkgs.joinToString(" ") { "'/data/data/$it'" }
        val script = SCRIPT.replace("§", "$").replace("@DIRS@", dirs)
        val p = ProcessBuilder("su", "-c", script).redirectErrorStream(false).start()
        thread(isDaemon = true) { try { p.errorStream.readBytes() } catch (_: Exception) {} }
        val ins = BufferedInputStream(p.inputStream, 65536)
        val st = State()
        val deadline = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < deadline) {
            val line = readLine(ins) ?: break
            if (line == "@@END") break
            if (!line.startsWith("@@F ")) continue
            val rest = line.substring(4)
            val sp = rest.indexOf(' ')
            if (sp < 0) continue
            val size = rest.substring(0, sp).toIntOrNull() ?: continue
            val path = rest.substring(sp + 1)
            val buf = ByteArray(size)
            var n = 0
            while (n < size) {
                val r = ins.read(buf, n, size - n)
                if (r < 0) break
                n += r
            }
            st.files++
            analyze(String(buf, 0, n, Charsets.ISO_8859_1), path, devId, st)
        }
        p.destroy()

        AppLog.add("keyfinder: ${st.files} arquivos lidos; devId em ${st.idFiles}")
        if (st.keys.isEmpty()) {
            AppLog.add("keyfinder: nenhuma local_key encontrada" +
                if (devId.isNotEmpty() && st.idFiles == 0) " (device_id não aparece: dados criptografados ou id errado)" else "")
            return
        }
        for (k in st.keys) AppLog.add("local_key candidata: $k")
        for (u in st.uuids) AppLog.add("uuid candidato: $u")
        if (st.keys.size == 1) {
            prefs.localKey = st.keys.first()
            AppLog.add("local_key preenchida automaticamente")
        } else {
            AppLog.add("várias candidatas: teste uma a uma no campo local_key")
        }
        if (st.uuids.size == 1) {
            prefs.devUuid = st.uuids.first()
            AppLog.add("uuid preenchido automaticamente")
        }
    }

    private fun analyze(text: String, path: String, devId: String, st: State) {
        val short = path.removePrefix("/data/data/")
        if (devId.isNotEmpty()) {
            val idxs = allIndexes(text, devId)
            if (idxs.isEmpty()) return
            st.idFiles++
            AppLog.add("devId em $short (${idxs.size}x)")
            if (st.snips < 3) {
                st.snips++
                val a = maxOf(0, idxs[0] - 60)
                val b = minOf(text.length, idxs[0] + devId.length + 120)
                AppLog.add("  ctx: " + printable(text.substring(a, b)))
            }
            for (i in idxs) {
                val a = maxOf(0, i - 1500)
                val b = minOf(text.length, i + devId.length + 1500)
                val w = text.substring(a, b)
                val center = i - a
                val keys = R_KEY.findAll(w).toList().sortedBy { Math.abs(it.range.first - center) }
                if (keys.isNotEmpty()) st.keys.add(keys[0].groupValues[1])
                keys.drop(1).forEach { st.otherKeys.add(it.groupValues[1]) }
                val us = R_UUID.findAll(w).toList().sortedBy { Math.abs(it.range.first - center) }
                if (us.isNotEmpty()) st.uuids.add(us[0].groupValues[1])
            }
        } else {
            for (m in R_KEY.findAll(text)) {
                if (st.weakLogged >= 30) return
                val key = m.groupValues[1]
                val before = text.substring(maxOf(0, m.range.first - 400), m.range.first)
                val id = R_ID.findAll(before).map { it.value }
                    .lastOrNull { t -> t.any { it.isDigit() } && t.any { it.isLetter() } } ?: "?"
                if (st.keys.add(key)) {
                    st.weakLogged++
                    AppLog.add("localKey=$key devId≈$id ($short)")
                }
            }
        }
    }

    private fun allIndexes(text: String, sub: String): List<Int> {
        val out = ArrayList<Int>()
        var i = text.indexOf(sub)
        while (i >= 0 && out.size < 50) {
            out.add(i)
            i = text.indexOf(sub, i + sub.length)
        }
        return out
    }

    private fun printable(s: String) = s.map { if (it.code in 32..126) it else '.' }.joinToString("")

    private fun readLine(ins: InputStream): String? {
        val sb = ByteArrayOutputStream()
        while (true) {
            val c = ins.read()
            if (c == -1) return if (sb.size() == 0) null else sb.toString("ISO-8859-1")
            if (c == '\n'.code) return sb.toString("ISO-8859-1")
            if (sb.size() < 8192) sb.write(c)
        }
    }
}
