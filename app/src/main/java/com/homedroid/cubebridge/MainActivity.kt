package com.homedroid.cubebridge

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var nameEt: EditText
    private lateinit var cmdEt: EditText
    private lateinit var macEt: EditText
    private lateinit var devIdEt: EditText
    private lateinit var keyEt: EditText
    private lateinit var uuidEt: EditText
    private lateinit var dpEt: EditText
    private lateinit var dedupeEt: EditText
    private lateinit var bleCb: CheckBox
    private lateinit var offCb: CheckBox
    private lateinit var autoCb: CheckBox
    private lateinit var toggle: Button

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1500)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        fun add(v: View) = col.addView(v, LinearLayout.LayoutParams(-1, -2))
        fun label(t: String) = add(TextView(this).apply { text = t; textSize = 12f; setPadding(0, dp(8), 0, 0) })
        fun field(value: String, mono: Boolean = true): EditText {
            val e = EditText(this).apply {
                setText(value)
                setSingleLine(true)
                textSize = 13f
                if (mono) typeface = Typeface.MONOSPACE
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            add(e)
            return e
        }

        status = TextView(this).apply { textSize = 16f }
        add(status)

        label("Nome do dispositivo na Alexa")
        nameEt = field(prefs.name, mono = false)

        label("— Cube via Bluetooth (Tuya BLE) —")
        bleCb = CheckBox(this).apply {
            text = "Usar BLE direto (em vez do comando shell)"
            isChecked = prefs.useBle
        }
        add(bleCb)
        offCb = CheckBox(this).apply {
            text = "Apertar também ao DESLIGAR"
            isChecked = prefs.pressOff
        }
        add(offCb)
        label("Ignorar comandos repetidos por (segundos)")
        dedupeEt = field(prefs.dedupeSec.toString())
        label("MAC BLE do Cube (use Escanear)")
        macEt = field(prefs.bleMac)
        label("device_id (Tuya IoT)")
        devIdEt = field(prefs.devId)
        label("local_key (Tuya IoT)")
        keyEt = field(prefs.localKey)
        label("uuid (Tuya IoT)")
        uuidEt = field(prefs.devUuid)
        label("DP do aperto (CubeTouch II = 1)")
        dpEt = field(prefs.dpId.toString())

        add(Button(this).apply {
            text = "Escanear BLE (8 s)"
            setOnClickListener { BleWorker.scan(this@MainActivity) }
        })
        add(Button(this).apply {
            text = "Procurar local_key no Smart Life (root)"
            setOnClickListener {
                saveCfg()
                KeyFinder.run(prefs) {
                    runOnUiThread {
                        keyEt.setText(prefs.localKey)
                        uuidEt.setText(prefs.devUuid)
                    }
                }
            }
        })
        add(Button(this).apply {
            text = "Testar BLE agora"
            setOnClickListener {
                saveCfg()
                BleWorker.press(this@MainActivity, prefs, true)
            }
        })

        label("— Modo shell (root) —")
        cmdEt = EditText(this).apply {
            setText(prefs.command)
            minLines = 3
            gravity = Gravity.TOP
            typeface = Typeface.MONOSPACE
            textSize = 13f
        }
        add(cmdEt)
        add(Button(this).apply {
            text = "Testar comando shell"
            setOnClickListener {
                saveCfg()
                val cmd = prefs.command
                thread(isDaemon = true) {
                    AppLog.add("teste manual...")
                    val r = Shell.su("STATE=on; $cmd")
                    AppLog.add("teste terminou" + if (r.isNotEmpty()) ": " + r.take(300) else "")
                }
            }
        })

        add(Button(this).apply {
            text = "Restaurar backup (root)"
            setOnClickListener { Backup.restore(prefs) { runOnUiThread { loadFields() } } }
        })
        add(Button(this).apply {
            text = "Salvar"
            setOnClickListener { saveCfg(); toast("Salvo") }
        })

        toggle = Button(this).apply {
            setOnClickListener {
                saveCfg()
                val i = Intent(this@MainActivity, BridgeService::class.java)
                if (BridgeService.running) stopService(i) else startForegroundService(i)
                handler.postDelayed({ refresh() }, 500)
            }
        }
        add(toggle)

        autoCb = CheckBox(this).apply {
            text = "Iniciar automaticamente no boot"
            isChecked = prefs.autostart
            setOnCheckedChangeListener { _, c -> prefs.autostart = c; Backup.save(this@MainActivity, prefs) }
        }
        add(autoCb)

        label("Log")
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
        }
        add(logView)

        setContentView(ScrollView(this).apply { addView(col) })

        // Reinstalou? Se as configurações estão vazias e há backup, restaura.
        Backup.restoreIfEmpty(prefs) { runOnUiThread { loadFields() } }
    }

    private fun saveCfg() {
        val n = nameEt.text.toString().trim()
        prefs.name = if (n.isEmpty()) "Cubo" else n
        prefs.command = cmdEt.text.toString()
        prefs.useBle = bleCb.isChecked
        prefs.pressOff = offCb.isChecked
        prefs.bleMac = macEt.text.toString().trim()
        prefs.devId = devIdEt.text.toString().trim()
        prefs.localKey = keyEt.text.toString().trim()
        prefs.devUuid = uuidEt.text.toString().trim()
        prefs.dpId = dpEt.text.toString().trim().toIntOrNull() ?: 1
        prefs.dedupeSec = dedupeEt.text.toString().trim().toIntOrNull() ?: 8
        Backup.save(this, prefs)
    }

    private fun loadFields() {
        nameEt.setText(prefs.name)
        cmdEt.setText(prefs.command)
        bleCb.isChecked = prefs.useBle
        offCb.isChecked = prefs.pressOff
        macEt.setText(prefs.bleMac)
        devIdEt.setText(prefs.devId)
        keyEt.setText(prefs.localKey)
        uuidEt.setText(prefs.devUuid)
        dpEt.setText(prefs.dpId.toString())
        dedupeEt.setText(prefs.dedupeSec.toString())
        autoCb.isChecked = prefs.autostart
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun refresh() {
        status.text = if (BridgeService.running) {
            "ATIVO em ${BridgeService.ip ?: "(sem Wi-Fi)"}:80\n" +
                "Diga: \"Alexa, descobrir dispositivos\""
        } else {
            "Parado"
        }
        toggle.text = if (BridgeService.running) "Parar serviço" else "Iniciar serviço"
        logView.text = AppLog.dump()
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        saveCfg()
        handler.removeCallbacks(tick)
        super.onPause()
    }
}
