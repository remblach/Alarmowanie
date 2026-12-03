package com.alarmowanie

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Odtwarzacz pliku audio na strumieniu ALARM (glosny nawet gdy multimedia sa wyciszone). */
class Player {
    private var mp: MediaPlayer? = null

    fun start(ctx: Context, uri: String, loop: Boolean) {
        stop()
        if (uri.isEmpty()) return
        val m = MediaPlayer()
        m.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        m.setDataSource(ctx, Uri.parse(uri))
        m.isLooping = loop
        m.prepare()
        m.start()
        mp = m
    }

    fun playing(): Boolean = try { mp?.isPlaying == true } catch (_: Exception) { false }

    fun stop() {
        try { mp?.stop() } catch (_: Exception) { }
        try { mp?.release() } catch (_: Exception) { }
        mp = null
    }
}

object Alarm {
    private const val CH = "alarm"

    /** Pokazuje ekran alarmu: bezposrednio oraz przez powiadomienie pelnoekranowe (ekran blokady). */
    fun show(ctx: Context, a: Action, rule: String, seq: String) {
        val i = Intent(ctx, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("message", a.message).putExtra("image", a.image).putExtra("sound", a.sound)
            .putExtra("loop", a.loop).putExtra("autoClose", a.autoClose)
            .putExtra("rule", rule).putExtra("seq", seq)
            .putExtra("time", SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()))

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "Alarm", NotificationManager.IMPORTANCE_HIGH))
            b = Notification.Builder(ctx, CH)
        } else {
            b = Notification.Builder(ctx).setPriority(Notification.PRIORITY_HIGH)
        }
        val pi = PendingIntent.getActivity(ctx, 2, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        b.setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("ALARM: $rule")
            .setContentText(a.message.ifEmpty { "Sekwencja $seq" })
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
        nm.notify(2, b.build())
        try { ctx.startActivity(i) } catch (_: Exception) { }
    }
}

class AlarmActivity : AppCompatActivity() {
    private val player = Player()
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true); setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String, size: Float, bold: Boolean, color: Int): TextView {
        val t = TextView(this)
        t.text = text; t.textSize = size; t.setTextColor(color); t.gravity = Gravity.CENTER
        if (bold) t.setTypeface(null, Typeface.BOLD)
        t.setPadding(px(8), px(6), px(8), px(6))
        return t
    }

    private fun show(i: Intent) {
        player.stop()
        h.removeCallbacksAndMessages(null)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(px(16), px(40), px(16), px(24))
        col.addView(tv("ALARM", 44f, true, Color.WHITE))
        val msg = i.getStringExtra("message") ?: ""
        if (msg.isNotEmpty()) col.addView(tv(msg, 26f, true, Color.WHITE))
        col.addView(tv("${i.getStringExtra("rule") ?: ""}   ${i.getStringExtra("seq") ?: ""}   ${i.getStringExtra("time") ?: ""}",
            14f, false, 0xFFFFD0D0.toInt()))

        val imgUri = i.getStringExtra("image") ?: ""
        if (imgUri.isNotEmpty()) {
            val bmp = decode(imgUri)
            if (bmp != null) {
                val iv = ImageView(this)
                iv.setImageBitmap(bmp)
                iv.adjustViewBounds = true
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                col.addView(iv, LinearLayout.LayoutParams(-1, -2))
            } else col.addView(tv("Nie można wczytać obrazu", 14f, false, Color.WHITE))
        }
        val close = Button(this)
        close.text = "ZAMKNIJ"
        close.textSize = 22f
        close.setOnClickListener { finish() }
        col.addView(close, LinearLayout.LayoutParams(-1, -2))

        val sv = ScrollView(this)
        sv.setBackgroundColor(0xFFB00000.toInt())
        sv.addView(col)
        setContentView(sv)

        val snd = i.getStringExtra("sound") ?: ""
        if (snd.isNotEmpty()) {
            try { player.start(this, snd, i.getBooleanExtra("loop", true)) }
            catch (e: Exception) { col.addView(tv("Dźwięk: ${e.message}", 14f, false, Color.WHITE)) }
        }
        val ac = i.getIntExtra("autoClose", 0)
        if (ac > 0) h.postDelayed({ finish() }, ac * 1000L)
    }

    private fun decode(uri: String): Bitmap? = try {
        val u = Uri.parse(uri)
        val o = BitmapFactory.Options()
        o.inJustDecodeBounds = true
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / s > 1600 || o.outHeight / s > 1600) s *= 2
        val o2 = BitmapFactory.Options()
        o2.inSampleSize = s
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o2) }
    } catch (_: Exception) { null }

    override fun onDestroy() {
        player.stop()
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
