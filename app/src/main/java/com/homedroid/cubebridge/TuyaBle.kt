package com.homedroid.cubebridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.ParcelUuid
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cliente mínimo do protocolo Tuya BLE (o mesmo da integração ha_tuya_ble do Home Assistant).
 * Fluxo: conecta -> notificações -> device info (chave de login) -> pairing (chave de sessão) -> envia DP.
 */
@SuppressLint("MissingPermission")
class TuyaBle(
    private val ctx: Context,
    private val mac: String,
    private val deviceId: String,
    localKey: String,
    private val uuid: String
) {
    companion object {
        val SERVICE: UUID = UUID.fromString("0000a201-0000-1000-8000-00805f9b34fb")
        val CH_NOTIFY: UUID = UUID.fromString("00002b10-0000-1000-8000-00805f9b34fb")
        val CH_WRITE: UUID = UUID.fromString("00002b11-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val MTU = 20
        const val DT_BOOL = 1
    }

    private class Frame(val seq: Long, val resp: Long, val code: Int, val data: ByteArray)

    private val lk6: ByteArray = localKey.take(6).toByteArray(Charsets.US_ASCII)
    private val loginKey: ByteArray = md5(lk6)
    @Volatile private var sessionKey: ByteArray? = null
    private var seq = 1
    private var protoVer = 2

    private val events = LinkedBlockingQueue<String>()
    private val frames = LinkedBlockingQueue<Frame>()
    private val writeAcks = LinkedBlockingQueue<Int>()
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null

    private val rxBuf = ByteArrayOutputStream()
    private var rxExpected = 0
    private var rxNext = 0

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                events.put("connected")
            } else {
                events.put("disconnected")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            events.put(if (status == BluetoothGatt.GATT_SUCCESS) "services" else "services-fail")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            events.put(if (status == BluetoothGatt.GATT_SUCCESS) "descwrite" else "descwrite-fail")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeAcks.put(status)
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value ?: return
            try {
                onNotify(v)
            } catch (e: Exception) {
                AppLog.add("BLE rx erro: ${e.message}")
            }
        }
    }

    /** Liga o DP `dpId` (booleano). Devolve "ok" ou o motivo da falha. */
    fun sendBool(dpId: Int, value: Boolean): String {
        var last = "?"
        for (attempt in 1..3) {
            last = try {
                attemptOnce(dpId, value)
            } catch (e: Exception) {
                "exceção ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                closeGatt()
            }
            if (last == "ok") return "ok"
            AppLog.add("BLE tentativa $attempt: $last")
            if (last.startsWith("pairing recusado")) break
            Thread.sleep(1000)
        }
        return last
    }

    @Suppress("DEPRECATION")
    private fun attemptOnce(dpId: Int, value: Boolean): String {
        events.clear(); frames.clear(); writeAcks.clear()
        synchronized(this) { rxBuf.reset(); rxExpected = 0; rxNext = 0 }
        sessionKey = null
        seq = 1
        protoVer = 2

        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return "sem adaptador Bluetooth"
        if (!adapter.isEnabled) return "Bluetooth desligado"
        val dev = adapter.getRemoteDevice(mac.trim().uppercase())
        gatt = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        if (!expect("connected", 15000)) return "não conectou (Cube longe, ou ocupado pelo Smart Life de outro celular?)"
        Thread.sleep(600)
        val g = gatt ?: return "gatt nulo"
        if (!g.discoverServices()) return "discoverServices falhou"
        if (!expect("services", 10000)) return "serviços não descobertos"
        // As características 2b10/2b11 ficam num serviço (geralmente 0x1910); procuramos em todos.
        val nc = findChar(g, CH_NOTIFY)
        val wc = findChar(g, CH_WRITE)
        if (nc == null || wc == null) {
            AppLog.add("BLE: serviços do aparelho: " + g.services.joinToString { it.uuid.toString().substring(4, 8) })
            return "características Tuya 2b10/2b11 não encontradas — MAC errado?"
        }
        writeChar = wc
        wc.writeType = if ((wc.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        g.setCharacteristicNotification(nc, true)
        val d = nc.getDescriptor(CCCD) ?: return "sem descritor CCCD"
        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (!g.writeDescriptor(d)) return "writeDescriptor falhou"
        if (!expect("descwrite", 5000)) return "notificações não habilitadas"

        // 1) device info (chave de login)
        val r0 = request(0x0000, ByteArray(0), 4, loginKey, 6000) ?: return "sem resposta ao device info"
        if (r0.data.size < 46) return "resposta de device info curta (${r0.data.size} bytes)"
        protoVer = r0.data[2].toInt() and 0xFF
        val srand = r0.data.copyOfRange(6, 12)
        val sk = md5(lk6 + srand)
        sessionKey = sk

        // 2) pairing (chave de sessão): uuid || local_key[:6] || device_id, completado com zeros até 44 bytes
        val bos = ByteArrayOutputStream()
        bos.write(uuid.toByteArray(Charsets.US_ASCII))
        bos.write(lk6)
        bos.write(deviceId.toByteArray(Charsets.US_ASCII))
        val raw = bos.toByteArray()
        val payload = raw.copyOf(maxOf(44, raw.size))
        val r1 = request(0x0001, payload, 5, sk, 6000) ?: return "sem resposta ao pairing"
        val ok = r1.data.size == 1 && (r1.data[0].toInt() == 0 || r1.data[0].toInt() == 2)
        if (!ok) return "pairing recusado (local_key, uuid ou device_id errados?) resp=${hex(r1.data)}"
        if (protoVer != 3) return "protocolo BLE $protoVer não suportado (só o 3)"

        // 3) datapoint
        val dps = byteArrayOf(dpId.toByte(), DT_BOOL.toByte(), 1, if (value) 1 else 0)
        request(0x0002, dps, 5, sk, 3000)
        return "ok"
    }

    private fun findChar(g: BluetoothGatt, u: UUID): BluetoothGattCharacteristic? {
        for (svc in g.services) {
            val c = svc.getCharacteristic(u)
            if (c != null) return c
        }
        return null
    }

    private fun closeGatt() {
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { Thread.sleep(300) } catch (_: InterruptedException) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
        writeChar = null
    }

    private fun expect(name: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (true) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) return false
            val e = events.poll(left, TimeUnit.MILLISECONDS) ?: return false
            if (e == name) return true
            if (e == "disconnected" || e.endsWith("-fail")) return false
        }
    }

    // ---------------------------------------------------------------- pacotes

    private fun request(code: Int, data: ByteArray, flag: Int, key: ByteArray, timeoutMs: Long): Frame? {
        val s = seq++
        sendFrame(buildFrame(s, 0, code, data, flag, key))
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) return null
            val f = frames.poll(left, TimeUnit.MILLISECONDS) ?: return null
            if (f.resp == s.toLong()) return f
        }
    }

    private fun buildFrame(seqNum: Int, resp: Int, code: Int, data: ByteArray, flag: Int, key: ByteArray): ByteArray {
        val bb = ByteBuffer.allocate(12 + data.size)
        bb.putInt(seqNum)
        bb.putInt(resp)
        bb.putShort(code.toShort())
        bb.putShort(data.size.toShort())
        bb.put(data)
        val raw = bb.array()
        val crc = crc16(raw)
        val body = raw + byteArrayOf((crc shr 8).toByte(), crc.toByte())
        val padded = body.copyOf(((body.size + 15) / 16) * 16)
        val iv = ByteArray(16)
        SecureRandom().nextBytes(iv)
        val c = Cipher.getInstance("AES/CBC/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val enc = c.doFinal(padded)
        return byteArrayOf(flag.toByte()) + iv + enc
    }

    private fun sendFrame(enc: ByteArray) {
        var pos = 0
        var pnum = 0
        while (pos < enc.size) {
            val hdr = ByteArrayOutputStream()
            hdr.write(varint(pnum))
            if (pnum == 0) {
                hdr.write(varint(enc.size))
                hdr.write(protoVer shl 4)
            }
            val h = hdr.toByteArray()
            val n = minOf(MTU - h.size, enc.size - pos)
            writeChunk(h + enc.copyOfRange(pos, pos + n))
            pos += n
            pnum++
        }
    }

    @Suppress("DEPRECATION")
    private fun writeChunk(chunk: ByteArray) {
        val wc = writeChar ?: return
        wc.value = chunk
        writeAcks.clear()
        if (gatt?.writeCharacteristic(wc) != true) {
            AppLog.add("BLE: writeCharacteristic recusado")
            return
        }
        writeAcks.poll(1000, TimeUnit.MILLISECONDS)
    }

    private fun onNotify(d: ByteArray) {
        synchronized(this) {
            if (d.isEmpty()) return
            val (pn, p1) = readVarint(d, 0)
            var pos = p1
            if (pn == 0) {
                rxBuf.reset()
                val (len, p2) = readVarint(d, pos)
                rxExpected = len
                pos = p2 + 1 // pula o byte de versão
                rxNext = 1
            } else if (pn == rxNext && rxExpected > 0) {
                rxNext++
            } else {
                rxBuf.reset()
                rxExpected = 0
                return
            }
            if (pos > d.size) return
            rxBuf.write(d, pos, d.size - pos)
            if (rxExpected > 0 && rxBuf.size() >= rxExpected) {
                val enc = rxBuf.toByteArray()
                rxBuf.reset()
                rxExpected = 0
                parse(enc)
            }
        }
    }

    private fun parse(enc: ByteArray) {
        if (enc.size < 33) return
        val flag = enc[0].toInt() and 0xFF
        val key = when (flag) {
            4 -> loginKey
            5 -> sessionKey
            else -> null
        }
        if (key == null) {
            AppLog.add("BLE: frame com flag $flag ignorado")
            return
        }
        val iv = enc.copyOfRange(1, 17)
        var ct = enc.copyOfRange(17, enc.size)
        ct = ct.copyOf(ct.size - ct.size % 16)
        val c = Cipher.getInstance("AES/CBC/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val pt = c.doFinal(ct)
        if (pt.size < 12) return
        val bb = ByteBuffer.wrap(pt)
        val sq = bb.int.toLong() and 0xFFFFFFFFL
        val rp = bb.int.toLong() and 0xFFFFFFFFL
        val code = bb.short.toInt() and 0xFFFF
        val len = bb.short.toInt() and 0xFFFF
        if (12 + len > pt.size) return
        frames.put(Frame(sq, rp, code, pt.copyOfRange(12, 12 + len)))
    }

    // ---------------------------------------------------------------- utilidades

    private fun md5(b: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(b)

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun crc16(b: ByteArray): Int {
        var crc = 0xFFFF
        for (x in b) {
            crc = crc xor (x.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    private fun varint(v: Int): ByteArray {
        var x = v
        val o = ByteArrayOutputStream()
        do {
            var b = x and 0x7F
            x = x ushr 7
            if (x != 0) b = b or 0x80
            o.write(b)
        } while (x != 0)
        return o.toByteArray()
    }

    private fun readVarint(d: ByteArray, start: Int): Pair<Int, Int> {
        var result = 0
        var shift = 0
        var pos = start
        while (pos < d.size && shift <= 28) {
            val b = d[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        return Pair(result, pos)
    }
}

/** Fila única para operações BLE (uma conexão por vez). */
object BleWorker {
    private val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "cb-ble").apply { isDaemon = true } }

    fun press(ctx: Context, prefs: Prefs, on: Boolean) {
        if (!on && !prefs.pressOff) {
            AppLog.add("BLE: DESLIGAR ignorado (opção desmarcada)")
            return
        }
        val app = ctx.applicationContext
        ex.execute {
            val mac = prefs.bleMac.trim()
            val id = prefs.devId.trim()
            val key = prefs.localKey.trim()
            val uu = prefs.devUuid.trim()
            if (mac.isEmpty() || id.isEmpty() || key.length < 6 || uu.isEmpty()) {
                AppLog.add("BLE: preencha MAC, device_id, local_key e uuid")
                return@execute
            }
            AppLog.add("BLE: conectando ao Cube...")
            val r = TuyaBle(app, mac, id, key, uu).sendBool(prefs.dpId, true)
            AppLog.add(if (r == "ok") "BLE: Cube acionado" else "BLE falhou: $r")
        }
    }

    fun scan(ctx: Context) {
        val app = ctx.applicationContext
        ex.execute { BleScan.run(app) }
    }
}

@SuppressLint("MissingPermission")
object BleScan {
    private class Seen(val name: String, var rssi: Int, var tuya: Boolean)

    fun run(ctx: Context, secs: Long = 10) {
        Shell.su("pm grant ${ctx.packageName} android.permission.ACCESS_FINE_LOCATION")
        val granted = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val locOn = try { lm.isLocationEnabled } catch (_: Exception) { true }
        AppLog.add("scan: permissão localização=${if (granted) "ok" else "NEGADA"}, localização do sistema=${if (locOn) "ligada" else "DESLIGADA"}")
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val sc = adapter?.bluetoothLeScanner
        if (sc == null) {
            AppLog.add("scan: Bluetooth desligado ou indisponível")
            return
        }
        AppLog.add("scan BLE por ${secs}s... (Smart Life fechado em todos os celulares?)")
        val seen = HashMap<String, Seen>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val addr = r.device.address
                val rec = r.scanRecord
                val byUuid = rec?.serviceUuids?.any { it.uuid == TuyaBle.SERVICE } == true
                val byData = rec?.serviceData?.containsKey(ParcelUuid(TuyaBle.SERVICE)) == true
                val name = rec?.deviceName ?: r.device.name ?: ""
                val tuya = byUuid || byData || name.startsWith("TY")
                val cur = seen[addr]
                if (cur == null) seen[addr] = Seen(name, r.rssi, tuya)
                else { if (r.rssi > cur.rssi) cur.rssi = r.rssi; if (tuya) cur.tuya = true }
            }

            override fun onScanFailed(errorCode: Int) {
                AppLog.add("scan falhou (código $errorCode)")
            }
        }
        sc.startScan(cb)
        try { Thread.sleep(secs * 1000) } catch (_: InterruptedException) {}
        sc.stopScan(cb)
        val tuyaList = seen.filter { it.value.tuya }
        AppLog.add("scan terminou: ${tuyaList.size} Tuya de ${seen.size} dispositivos BLE")
        for ((a, v) in tuyaList.entries.sortedByDescending { it.value.rssi }) {
            AppLog.add("BLE Tuya: $a  \"${v.name}\"  rssi=${v.rssi}")
        }
        if (tuyaList.isEmpty()) {
            AppLog.add("nenhum Tuya; os mais fortes:")
            for ((a, v) in seen.entries.sortedByDescending { it.value.rssi }.take(12)) {
                AppLog.add("  $a  \"${v.name}\"  rssi=${v.rssi}")
            }
        }
    }
}
