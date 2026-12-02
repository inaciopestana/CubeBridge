package com.homedroid.cubebridge

import java.util.concurrent.TimeUnit

object Shell {
    /** Roda `su -c <cmd>` e devolve stdout+stderr (ou uma mensagem de erro). */
    fun su(cmd: String, timeoutSec: Long = 30): String {
        return try {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val out = StringBuffer()
            val reader = Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') }
                } catch (_: Exception) {
                }
            }
            reader.start()
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return "timeout (${timeoutSec}s)"
            }
            reader.join(1000)
            out.toString().trim()
        } catch (e: Exception) {
            "erro: ${e.message}"
        }
    }
}
