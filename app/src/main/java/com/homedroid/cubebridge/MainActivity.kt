package com.homedroid.cubebridge

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

        status = TextView(this).apply { textSize = 16f }
        add(status)

        add(TextView(this).apply { text = "\nNome do dispositivo na Alexa"; textSize = 12f })
        nameEt = EditText(this).apply {
            setText(prefs.name)
            setSingleLine(true)
        }
        add(nameEt)

        add(TextView(this).apply {
            text = "Comando root ao acionar (variável STATE = on/off)"
            textSize = 12f
        })
        cmdEt = EditText(this).apply {
            setText(prefs.command)
            minLines = 3
            gravity = Gravity.TOP
            typeface = Typeface.MONOSPACE
            textSize = 13f
        }
        add(cmdEt)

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

        add(Button(this).apply {
            text = "Testar comando agora"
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

        add(CheckBox(this).apply {
            text = "Iniciar automaticamente no boot"
            isChecked = prefs.autostart
            setOnCheckedChangeListener { _, c -> prefs.autostart = c }
        })

        add(TextView(this).apply { text = "\nLog"; textSize = 12f })
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
        }
        add(logView)

        setContentView(ScrollView(this).apply { addView(col) })
    }

    private fun saveCfg() {
        val n = nameEt.text.toString().trim()
        prefs.name = if (n.isEmpty()) "Cubo" else n
        prefs.command = cmdEt.text.toString()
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
        handler.removeCallbacks(tick)
        super.onPause()
    }
}
