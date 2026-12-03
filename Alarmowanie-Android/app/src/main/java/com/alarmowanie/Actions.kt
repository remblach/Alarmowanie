package com.alarmowanie

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Wywolywac z watku roboczego (nie z glownego). */
object Actions {
    fun run(ctx: Context, a: Action, rule: String = "TEST", seq: String = "") {
        if (a.type == "popup") { Alarm.show(ctx, a, rule, seq); return }
        if (a.type == "sound") { playBlocking(ctx, a); return }
        val set: (Boolean) -> Unit =
            if (a.type == "usb") { on -> usbSet(ctx, a, on) } else { on -> tuyaSet(a, on) }
        when (a.state) {
            "on" -> set(true)
            "off" -> set(false)
            else -> { set(true); Thread.sleep((a.seconds * 1000).toLong()); set(false) }
        }
    }

    private fun playBlocking(ctx: Context, a: Action) {
        val p = Player()
        try {
            p.start(ctx, a.sound, a.seconds > 0)   // seconds > 0: zapetlaj przez ten czas
            val t0 = System.currentTimeMillis()
            if (a.seconds > 0) Thread.sleep((a.seconds * 1000).toLong())
            else {
                Thread.sleep(300)
                while (p.playing() && System.currentTimeMillis() - t0 < 600_000) Thread.sleep(300)
            }
        } finally { p.stop() }
    }

    // ---- przekaznik USB (CH340 / LCUS): A0 kanal stan suma
    private fun usbSet(ctx: Context, a: Action, on: Boolean) {
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val drv = UsbSerialProber.getDefaultProber().findAllDrivers(mgr).firstOrNull()
            ?: throw IllegalStateException("Nie znaleziono przekaźnika USB (kabel OTG?)")
        if (!mgr.hasPermission(drv.device)) requestPermission(ctx, mgr, drv.device)
        val conn = mgr.openDevice(drv.device)
            ?: throw IllegalStateException("Brak zgody na dostęp do USB")
        val port = drv.ports[0]
        try {
            port.open(conn)
            port.setParameters(a.baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            val st = if (on) 1 else 0
            val ch = a.channel
            port.write(byteArrayOf(0xA0.toByte(), ch.toByte(), st.toByte(), ((0xA0 + ch + st) and 0xFF).toByte()), 1000)
            Thread.sleep(50)
        } finally {
            try { port.close() } catch (_: Exception) { }
        }
    }

    private fun requestPermission(ctx: Context, mgr: UsbManager, dev: UsbDevice) {
        val action = "com.alarmowanie.USB_PERMISSION"
        val latch = CountDownLatch(1)
        val rcv = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { latch.countDown() }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(rcv, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(rcv, IntentFilter(action))
        }
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(action).setPackage(ctx.packageName), flags)
        mgr.requestPermission(dev, pi)
        latch.await(30, TimeUnit.SECONDS)
        try { ctx.unregisterReceiver(rcv) } catch (_: Exception) { }
    }

    // ---- gniazdko Tuya, lokalnie, protokol 3.3 (AES-128-ECB, port 6668)
    private fun tuyaSet(a: Action, on: Boolean) {
        val json = JSONObject()
            .put("devId", a.devId).put("uid", a.devId)
            .put("t", (System.currentTimeMillis() / 1000).toString())
            .put("dps", JSONObject().put(a.dp.toString(), on))
            .toString()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(a.key.toByteArray(Charsets.UTF_8), "AES"))
        val enc = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val payload = "3.3".toByteArray(Charsets.US_ASCII) + ByteArray(12) + enc

        val buf = ByteBuffer.allocate(16 + payload.size + 8).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(0x000055AA)
        buf.putInt(1)                    // seqno
        buf.putInt(7)                    // CONTROL
        buf.putInt(payload.size + 8)
        buf.put(payload)
        val crc = CRC32()
        crc.update(buf.array(), 0, buf.position())
        buf.putInt(crc.value.toInt())
        buf.putInt(0x0000AA55)

        Socket().use { s ->
            s.connect(InetSocketAddress(a.ip, 6668), 5000)
            s.soTimeout = 3000
            s.getOutputStream().write(buf.array())
            s.getOutputStream().flush()
            try { s.getInputStream().read(ByteArray(256)) } catch (_: Exception) { }
        }
    }
}
