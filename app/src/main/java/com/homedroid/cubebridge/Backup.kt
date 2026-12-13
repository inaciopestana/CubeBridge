package com.homedroid.cubebridge

import android.content.Context
import kotlin.concurrent.thread

/**
 * Backup das configurações em /data/local/tmp (só root lê; sobrevive a desinstalar/reinstalar).
 * Ao abrir o app com as configurações vazias, restaura sozinho.
 */
object Backup {
    private const val FILE = "/data/local/tmp/cubebridge_cfg.xml"

    /** Nunca sobrescreve um backup bom com configurações vazias. */
    fun save(ctx: Context, prefs: Prefs) {
        if (prefs.devId.isEmpty() && prefs.localKey.isEmpty() && prefs.bleMac.isEmpty()) return
        val pkg = ctx.packageName
        thread(isDaemon = true) {
            try { Thread.sleep(700) } catch (_: InterruptedException) {}
            Shell.su("cat /data/data/$pkg/shared_prefs/cfg.xml > $FILE && chmod 600 $FILE")
        }
    }

    fun restoreIfEmpty(prefs: Prefs, onDone: () -> Unit) {
        if (prefs.devId.isNotEmpty() || prefs.localKey.isNotEmpty() || prefs.bleMac.isNotEmpty()) return
        restore(prefs, onDone)
    }

    /** Restaura do backup, sobrescrevendo o que houver. */
    fun restore(prefs: Prefs, onDone: () -> Unit) {
        thread(isDaemon = true) {
            val xml = Shell.su("cat $FILE 2>/dev/null")
            if (!xml.contains("<map")) {
                AppLog.add("backup: não consegui ler $FILE (sem root ou sem arquivo): ${xml.take(80)}")
                return@thread
            }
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
            if (strings.isEmpty() && bools.isEmpty() && ints.isEmpty()) {
                AppLog.add("backup: arquivo sem itens")
                return@thread
            }
            if ((strings["devId"] ?: "").isEmpty() && (strings["localKey"] ?: "").isEmpty()) {
                AppLog.add("backup: o arquivo tem as configurações vazias (foi sobrescrito?)")
                return@thread
            }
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
