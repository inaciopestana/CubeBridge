package com.homedroid.cubebridge

import android.content.Context
import java.util.Random

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    private fun str(k: String, def: String) = sp.getString(k, def) ?: def
    private fun put(k: String, v: String) { sp.edit().putString(k, v).apply() }

    /** Nome do dispositivo como a Alexa vai enxergar. */
    var name: String
        get() = str("name", "Cubo")
        set(v) = put("name", v)

    /** Comando shell executado como root quando a Alexa liga/desliga (modo shell). */
    var command: String
        get() = str("cmd", DEFAULT_CMD)
        set(v) = put("cmd", v)

    var autostart: Boolean
        get() = sp.getBoolean("autostart", false)
        set(v) { sp.edit().putBoolean("autostart", v).apply() }

    // ---- Cube via BLE direto (protocolo Tuya BLE) ----
    var useBle: Boolean
        get() = sp.getBoolean("useBle", false)
        set(v) { sp.edit().putBoolean("useBle", v).apply() }

    /** Também aperta o Cube quando a Alexa manda DESLIGAR. */
    var pressOff: Boolean
        get() = sp.getBoolean("pressOff", true)
        set(v) { sp.edit().putBoolean("pressOff", v).apply() }

    var bleMac: String
        get() = str("bleMac", "")
        set(v) = put("bleMac", v)
    var devId: String
        get() = str("devId", "")
        set(v) = put("devId", v)
    var localKey: String
        get() = str("localKey", "")
        set(v) = put("localKey", v)
    var devUuid: String
        get() = str("devUuid", "")
        set(v) = put("devUuid", v)
    var dpId: Int
        get() = sp.getInt("dpId", 1)
        set(v) { sp.edit().putInt("dpId", v).apply() }

    /** Ignora comandos da Alexa que cheguem até N segundos depois do anterior (a Echo às vezes repete). */
    var dedupeSec: Int
        get() = sp.getInt("dedupeSec", 8)
        set(v) { sp.edit().putInt("dedupeSec", v).apply() }

    /** Restaura valores de um backup (inclui o sufixo que define a identidade na Alexa). */
    fun importRaw(strings: Map<String, String>, bools: Map<String, Boolean>, ints: Map<String, Int>) {
        val e = sp.edit()
        strings.forEach { (k, v) -> e.putString(k, v) }
        bools.forEach { (k, v) -> e.putBoolean(k, v) }
        ints.forEach { (k, v) -> e.putInt(k, v) }
        e.apply()
    }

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
