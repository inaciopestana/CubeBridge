package com.homedroid.cubebridge

import android.content.Context
import java.util.Random

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    /** Nome do dispositivo como a Alexa vai enxergar. */
    var name: String
        get() = sp.getString("name", "Cubo") ?: "Cubo"
        set(v) { sp.edit().putString("name", v).apply() }

    /** Comando shell executado como root quando a Alexa liga/desliga. */
    var command: String
        get() = sp.getString("cmd", DEFAULT_CMD) ?: DEFAULT_CMD
        set(v) { sp.edit().putString("cmd", v).apply() }

    var autostart: Boolean
        get() = sp.getBoolean("autostart", false)
        set(v) { sp.edit().putBoolean("autostart", v).apply() }

    private val suffix: String
        get() {
            val cur = sp.getString("sfx", null)
            if (cur != null) return cur
            val r = Random()
            val n = (0 until 3).joinToString("") { "%02x".format(r.nextInt(256)) }
            sp.edit().putString("sfx", n).apply()
            return n
        }

    /** MAC falso (prefixo Philips) em 12 hex minúsculos. */
    val mac12: String get() = "001788$suffix"
    val macColon: String get() = mac12.chunked(2).joinToString(":")
    val bridgeId: String get() = "001788FFFE$suffix".uppercase()

    companion object {
        const val DEFAULT_CMD = "echo \"\$(date '+%F %T') estado=\$STATE\" >> /sdcard/cubebridge_test.txt"
    }
}
