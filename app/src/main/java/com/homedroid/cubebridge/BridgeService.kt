package com.homedroid.cubebridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

class BridgeService : Service() {

    companion object {
        @Volatile var running = false
        @Volatile var ip: String? = null
        private const val CHANNEL = "cubebridge"
        private const val RULE = "-p tcp --dport 80 -j REDIRECT --to-ports ${BridgeCore.HTTP_PORT}"
    }

    private var core: BridgeCore? = null
    private var worker: Thread? = null
    private var mlock: WifiManager.MulticastLock? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification())
        if (worker == null) {
            running = true
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            mlock = wm.createMulticastLock("cubebridge").apply {
                setReferenceCounted(false)
                acquire()
            }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cubebridge:svc").apply {
                setReferenceCounted(false)
                acquire()
            }
            worker = thread(name = "cb-worker", isDaemon = true) { loop() }
        }
        return START_STICKY
    }

    private fun loop() {
        AppLog.add("serviço iniciado")
        val doze = Shell.su("dumpsys deviceidle whitelist +$packageName")
        AppLog.add("root/doze: " + doze.take(100).ifEmpty { "ok" })
        val prefs = Prefs(this)
        Shell.su("pm grant $packageName android.permission.ACCESS_FINE_LOCATION")
        while (running) {
            val now = localIp()
            if (now != ip) {
                core?.stop()
                core = null
                ip = now
                if (now != null) {
                    AppLog.add("IP da LAN: $now")
                    core = BridgeCore(applicationContext, prefs, now).also { it.start() }
                } else {
                    AppLog.add("sem Wi-Fi/Ethernet")
                }
            }
            val r = Shell.su("iptables -w -t nat -C PREROUTING $RULE 2>/dev/null || iptables -w -t nat -A PREROUTING $RULE")
            if (r.isNotEmpty()) AppLog.add("iptables: ${r.take(200)}")
            try {
                Thread.sleep(20000)
            } catch (_: InterruptedException) {
            }
        }
        core?.stop()
        core = null
    }

    private fun localIp(): String? {
        try {
            val list = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (ni in list) {
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                        return a.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "CubeBridge", NotificationManager.IMPORTANCE_LOW)
        )
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("CubeBridge ativo")
            .setContentText("Alexa → este celular")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(pi)
            .build()
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        worker = null
        try { mlock?.release() } catch (_: Exception) {}
        try { wake?.release() } catch (_: Exception) {}
        thread(isDaemon = true) { Shell.su("iptables -w -t nat -D PREROUTING $RULE") }
        ip = null
        AppLog.add("serviço parado")
        super.onDestroy()
    }
}
