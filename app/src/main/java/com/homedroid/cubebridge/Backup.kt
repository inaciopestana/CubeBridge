package com.homedroid.cubebridge

import android.content.Context
import kotlin.concurrent.thread

/**
 * Backup das configurações em /data/local/tmp (só root lê; sobrevive a desinstalar/reinstalar).
 * Ao abrir o app com as configurações vazias, restaura sozinho.
 */
object Backup {
    private const val FILE = "/data/local/tmp/cubebridge_cfg.xml"

    fun save(ctx: Context) {
        val pkg = ctx.packageName
        thread(isDaemon = true) {
            try { Thread.sleep(700) } catch (_: InterruptedException) {}
            Shell.su("cat /data/data/$pkg/shared_prefs/cfg.xml > $FILE && chmod 600 $FILE")
        }
    }

    fun restoreIfEmpty(prefs: Prefs, onDone: () -> Unit) {
        if (prefs.devId.isNotEmpty() || prefs.localKey.isNotEmpty() || prefs.bleMac.isNotEmpty()) return
        thread(isDaemon = true) {
            val xml = Shell.su("cat $FILE 2>/dev/null")
            if (!xml.contains("<map")) return@thread
            val strings = HashMap<String, String>()
            val bools = HashMap<String, Boolean>()
            val ints = HashMap<String, Int>()
            Regex("<string name=\"([^\"]+)\">(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml).forEach { strings[it.groupValues[1]] = unescape(it.groupValues[2]) }
            Regex("<string name=\"([^\"]+)\"\\s*/>").findAll(xml).forEach { strings[it.groupValues[1]] = "" }
            Regex("<boolean name=\"([^\"]+)\" value=\"(true|false)\"\\s*/>")
                .findAll(xml).forEach { bools[it.groupValues[1]] = it.groupValues[2] == "true" }
            Regex("<int name=\"([^\"]+)\" value=\"(-?\\d+)\"\\s*/>")
                .findAll(xml).forEach { ints[it.groupValues[1]] = it.groupValues[2].toInt() }
            if (strings.isEmpty() && bools.isEmpty() && ints.isEmpty()) return@thread
            prefs.importRaw(strings, bools, ints)
            AppLog.add("configurações restauradas do backup (${strings.size + bools.size + ints.size} itens)")
            onDone()
        }
    }

    private fun unescape(s: String): String {
        var r = Regex("&#(\\d+);").replace(s) { it.groupValues[1].toInt().toChar().toString() }
        r = r.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        return r.replace("&amp;", "&")
    }
}
