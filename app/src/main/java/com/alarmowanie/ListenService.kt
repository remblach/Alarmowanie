package com.alarmowanie

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class ListenService : Service() {
    companion object {
        @Volatile var decoder: StqcDecoder? = null
    }

    @Volatile private var run = false
    private var worker: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private val last = HashMap<String, Long>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (worker?.isAlive != true) startListening()
        return START_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("listen", "Nasłuch", NotificationManager.IMPORTANCE_LOW))
            b = Notification.Builder(this, "listen")
        } else {
            b = Notification.Builder(this)
        }
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = b.setContentTitle("Alarmowanie")
            .setContentText("Nasłuchuję sekwencji DSP-50")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
    }

    private fun startListening() {
        run = true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Alarmowanie:listen").also { it.acquire() }
        Bus.running = true
        worker = thread(name = "stqc") {
            val rate = 16000
            val dec = StqcDecoder(rate) { groups -> handleCall(groups) }
            dec.threshold = Store.threshold(this)
            decoder = dec
            var rec: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, dec.n * 8))
                rec.startRecording()
                Bus.main.post { Bus.listener?.onStatus("Nasłuchuję ($rate Hz)") }
                val s = ShortArray(dec.n)
                val f = FloatArray(dec.n)
                var lastUi = 0L
                while (run) {
                    var got = 0
                    while (got < dec.n && run) {
                        val r = rec.read(s, got, dec.n - got)
                        if (r <= 0) throw IllegalStateException("Błąd odczytu mikrofonu ($r)")
                        got += r
                    }
                    if (!run) break
                    for (i in 0 until dec.n) f[i] = s[i] / 32768f
                    val tone = dec.feed(f)
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 80) {
                        lastUi = now
                        val rms = dec.rms
                        Bus.main.post { Bus.listener?.onLevel(rms, tone) }
                    }
                }
            } catch (e: Exception) {
                Bus.main.post { Bus.listener?.onStatus("Błąd audio: ${e.message}") }
            } finally {
                try { rec?.stop() } catch (_: Exception) { }
                try { rec?.release() } catch (_: Exception) { }
                decoder = null
            }
        }
    }

    private fun handleCall(groups: List<List<Int>>) {
        val dec = groups.map { Stqc.decode(it) }
        val vals = dec.map { it.first }
        val digits = dec.map { it.second }
        val fired = ArrayList<String>()
        for (r in Store.load(this)) {
            if (!r.enabled || !Store.matches(r.pattern, vals)) continue
            val now = System.currentTimeMillis()
            if (now - (last[r.pattern] ?: 0L) < r.cooldown * 1000) continue
            last[r.pattern] = now
            fired.add(r.name)
            thread {
                for (a in r.actions) {
                    try { Actions.run(applicationContext, a, r.name, vals.joinToString("/")) }
                    catch (e: Exception) { Bus.main.post { Bus.listener?.onStatus("Błąd reakcji: ${e.message}") } }
                }
            }
        }
        val row = CallRow(SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()), vals, digits, fired)
        Bus.main.post { Bus.history.add(0, row); Bus.listener?.onCall(row) }
    }

    override fun onDestroy() {
        run = false
        try { worker?.join(1000) } catch (_: Exception) { }
        try { wake?.release() } catch (_: Exception) { }
        Bus.running = false
        Bus.main.post { Bus.listener?.onStatus("Zatrzymany") }
        super.onDestroy()
    }
}
