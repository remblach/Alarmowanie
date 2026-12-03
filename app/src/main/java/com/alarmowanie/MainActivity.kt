package com.alarmowanie

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), Bus.Listener {
    private lateinit var btn: Button
    private lateinit var status: TextView
    private lateinit var level: ProgressBar
    private lateinit var histLv: ListView
    private lateinit var rulesLv: ListView
    private lateinit var histAd: ArrayAdapter<String>
    private lateinit var rulesAd: ArrayAdapter<String>
    private var rules = mutableListOf<Rule>()
    private var pickCb: ((Uri) -> Unit)? = null
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            pickCb?.invoke(uri)
        }
    }
    private fun pick(mime: Array<String>, cb: (Uri) -> Unit) { pickCb = cb; picker.launch(mime) }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Alarmowanie – DSP-50"
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(px(12), px(8), px(12), px(8))

        val top = LinearLayout(this)
        top.gravity = android.view.Gravity.CENTER_VERTICAL
        btn = Button(this)
        btn.text = "Start"
        btn.setOnClickListener { toggle() }
        status = TextView(this)
        status.text = "Zatrzymany"
        status.setPadding(px(12), 0, 0, 0)
        top.addView(btn)
        top.addView(status)
        root.addView(top)

        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        level.max = 100
        root.addView(level)

        root.addView(label("Czułość"))
        val sens = SeekBar(this)
        sens.max = 70
        sens.progress = ((Store.threshold(this) * 100).toInt() - 20).coerceIn(0, 70)
        sens.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val th = (20 + p) / 100.0
                Store.setThreshold(this@MainActivity, th)
                ListenService.decoder?.threshold = th
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        root.addView(sens)

        root.addView(label("Usłyszane sekwencje (dotknij, aby dodać reakcję)"))
        histAd = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        histLv = ListView(this)
        histLv.adapter = histAd
        histLv.setOnItemClickListener { _, _, pos, _ ->
            val row = Bus.history[pos]
            ruleDialog(null, row.vals.joinToString("/")) { r ->
                rules.add(r); Store.save(this, rules); refreshRules()
            }
        }
        root.addView(histLv, LinearLayout.LayoutParams(-1, 0, 1f))

        root.addView(label("Reakcje (dotknij = edytuj, przytrzymaj = test/usuń)"))
        rulesAd = ArrayAdapter(this, android.R.layout.simple_list_item_1, ArrayList<String>())
        rulesLv = ListView(this)
        rulesLv.adapter = rulesAd
        rulesLv.setOnItemClickListener { _, _, pos, _ ->
            ruleDialog(rules[pos], "") { r ->
                rules[pos] = r; Store.save(this, rules); refreshRules()
            }
        }
        rulesLv.setOnItemLongClickListener { _, _, pos, _ ->
            AlertDialog.Builder(this).setItems(arrayOf("Testuj", "Usuń")) { _, w ->
                if (w == 0) testRule(rules[pos]) else {
                    AlertDialog.Builder(this).setMessage("Usunąć regułę?")
                        .setPositiveButton("Usuń") { _, _ ->
                            rules.removeAt(pos); Store.save(this, rules); refreshRules()
                        }.setNegativeButton("Anuluj", null).show()
                }
            }.show()
            true
        }
        root.addView(rulesLv, LinearLayout.LayoutParams(-1, 0, 1f))

        val add = Button(this)
        add.text = "Dodaj regułę ręcznie"
        add.setOnClickListener {
            ruleDialog(null, "") { r -> rules.add(r); Store.save(this, rules); refreshRules() }
        }
        root.addView(add)
        val perm = Button(this)
        perm.text = "Zezwól na okna alarmu (nad innymi aplikacjami)"
        perm.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) { toast("Nie można otworzyć ustawień: ${e.message}") }
        }
        root.addView(perm)
        setContentView(root)
        rules = Store.load(this)
        refreshRules()
    }

    private fun label(t: String): TextView {
        val v = TextView(this)
        v.text = t
        v.setPadding(0, px(8), 0, px(2))
        v.setTypeface(null, android.graphics.Typeface.BOLD)
        return v
    }

    override fun onResume() {
        super.onResume()
        Bus.listener = this
        btn.text = if (Bus.running) "Stop" else "Start"
        refreshHistory()
    }

    override fun onPause() {
        Bus.listener = null
        super.onPause()
    }

    // ---- Bus.Listener
    override fun onLevel(rms: Double, tone: Int) {
        level.progress = (rms * 500).toInt().coerceAtMost(100)
        val t = if (tone < 0) "–" else "ton $tone (${Stqc.FREQS[tone].toInt()} Hz)"
        status.text = "Nasłuchuję  $t"
    }

    override fun onCall(row: CallRow) = refreshHistory()

    override fun onStatus(s: String) {
        status.text = s
        btn.text = if (Bus.running) "Stop" else "Start"
    }

    private fun refreshHistory() {
        histAd.clear()
        histAd.addAll(Bus.history.map {
            it.time + "   " + it.vals.joinToString(" / ") +
                (if (it.fired.isNotEmpty()) "   ➜ " + it.fired.joinToString(", ") else "")
        })
    }

    private fun refreshRules() {
        rulesAd.clear()
        rulesAd.addAll(rules.map {
            (if (it.enabled) "✔ " else "✘ ") + it.name + " — " + it.pattern + "\n" +
                it.actions.joinToString("; ") { a -> Store.describe(a) }
        })
    }

    // ---- start / stop
    private fun toggle() {
        if (Bus.running) {
            stopService(Intent(this, ListenService::class.java))
            btn.text = "Start"
            return
        }
        val need = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) ActivityCompat.requestPermissions(this, need.toTypedArray(), 1) else startListen()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            startListen()
        else toast("Do nasłuchu potrzebna jest zgoda na mikrofon")
    }

    private fun startListen() {
        ContextCompat.startForegroundService(this, Intent(this, ListenService::class.java))
        btn.text = "Stop"
    }

    private fun testRule(r: Rule) {
        thread {
            for (a in r.actions) {
                try { Actions.run(applicationContext, a) }
                catch (e: Exception) { runOnUiThread { toast("Błąd: ${e.message}") } }
            }
        }
    }

    // ---- dialogi
    private fun field(hint: String, text: String, numeric: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(text)
        if (numeric) e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        return e
    }

    private fun vbox(): LinearLayout {
        val b = LinearLayout(this)
        b.orientation = LinearLayout.VERTICAL
        b.setPadding(px(16), px(8), px(16), px(8))
        return b
    }

    private fun ruleDialog(old: Rule?, pattern: String, onSave: (Rule) -> Unit) {
        val acts = (old?.actions ?: emptyList()).toMutableList()
        val box = vbox()
        val name = field("Nazwa", old?.name ?: "")
        val pat = field("Sekwencja: 1231 lub 1234/1231 lub */1231", old?.pattern ?: pattern)
        val cd = field("Blokada powtórzeń [s]", (old?.cooldown ?: 10.0).toString(), true)
        val en = CheckBox(this)
        en.text = "Aktywna"
        en.isChecked = old?.enabled ?: true
        val list = vbox()
        fun redraw() {
            list.removeAllViews()
            acts.forEachIndexed { i, a ->
                val tv = TextView(this)
                tv.text = "• " + Store.describe(a)
                tv.textSize = 16f
                tv.setPadding(0, px(10), 0, px(10))
                tv.setOnClickListener { actionDialog(a) { n -> acts[i] = n; redraw() } }
                tv.setOnLongClickListener { acts.removeAt(i); redraw(); true }
                list.addView(tv)
            }
        }
        redraw()
        val addA = Button(this)
        addA.text = "Dodaj reakcję"
        addA.setOnClickListener { actionDialog(null) { n -> acts.add(n); redraw() } }
        val hint = TextView(this)
        hint.text = "Dotknij reakcji = edytuj, przytrzymaj = usuń"
        for (v in listOf<View>(name, pat, cd, en, list, addA, hint)) box.addView(v)

        AlertDialog.Builder(this)
            .setTitle("Reakcja na sekwencję")
            .setView(ScrollView(this).also { it.addView(box) })
            .setPositiveButton("Zapisz") { _, _ ->
                val p = pat.text.toString().trim()
                if (p.isEmpty()) { toast("Podaj sekwencję"); return@setPositiveButton }
                onSave(Rule(name.text.toString().trim().ifEmpty { p }, p, en.isChecked,
                    cd.text.toString().replace(',', '.').toDoubleOrNull() ?: 10.0, acts))
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun actionDialog(old: Action?, onOk: (Action) -> Unit) {
        val a = old ?: Action()
        val box = vbox()
        val sType = Spinner(this)
        sType.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Przekaźnik USB", "Gniazdko Tuya", "Okno alarmu (tekst/obraz/dźwięk)", "Tylko dźwięk"))
        sType.setSelection(when (a.type) { "tuya" -> 1; "popup" -> 2; "sound" -> 3; else -> 0 })

        val usbBox = vbox()
        val ch = field("Kanał przekaźnika", a.channel.toString(), true)
        val baud = field("Baud (LCUS: 9600)", a.baud.toString(), true)
        usbBox.addView(ch); usbBox.addView(baud)

        val tuyaBox = vbox()
        val devId = field("Device ID", a.devId)
        val ip = field("Adres IP", a.ip)
        val key = field("Local key (16 znaków)", a.key)
        val dp = field("Nr DP włącznika (zwykle 1)", a.dp.toString(), true)
        tuyaBox.addView(devId); tuyaBox.addView(ip); tuyaBox.addView(key); tuyaBox.addView(dp)

        // wybrane pliki trzymamy jako URI
        var imageUri = a.image
        var soundUri = a.sound
        fun fname(u: String) = if (u.isEmpty()) "(brak)" else Uri.parse(u).lastPathSegment?.substringAfterLast('/') ?: u

        val popupBox = vbox()
        val msg = field("Komunikat alarmu", a.message)
        val imgTv = TextView(this)
        val imgBtn = Button(this)
        imgBtn.text = "Wybierz obraz"
        val imgClr = Button(this)
        imgClr.text = "Usuń obraz"
        val sndTv = TextView(this)
        val sndBtn = Button(this)
        sndBtn.text = "Wybierz dźwięk"
        val sndClr = Button(this)
        sndClr.text = "Usuń dźwięk"
        val sndTv2 = TextView(this)
        fun refreshFiles() {
            imgTv.text = "Obraz: " + fname(imageUri)
            sndTv.text = "Dźwięk: " + fname(soundUri)
            sndTv2.text = "Dźwięk: " + fname(soundUri)
        }
        refreshFiles()
        imgBtn.setOnClickListener { pick(arrayOf("image/*")) { u -> imageUri = u.toString(); refreshFiles() } }
        imgClr.setOnClickListener { imageUri = ""; refreshFiles() }
        sndBtn.setOnClickListener { pick(arrayOf("audio/*")) { u -> soundUri = u.toString(); refreshFiles() } }
        sndClr.setOnClickListener { soundUri = ""; refreshFiles() }
        val loop = CheckBox(this)
        loop.text = "Powtarzaj dźwięk do zamknięcia okna"
        loop.isChecked = a.loop
        val autoClose = field("Zamknij okno po [s] (0 = ręcznie)", a.autoClose.toString(), true)
        for (v in listOf<View>(msg, imgTv, imgBtn, imgClr, sndTv, sndBtn, sndClr, loop, autoClose)) popupBox.addView(v)

        val soundBox = vbox()
        val soundSec = field("Czas [s] (0 = do końca pliku)", if (a.type == "sound") a.seconds.toString() else "0", true)
        val sndBtn2 = Button(this)
        sndBtn2.text = "Wybierz dźwięk"
        sndBtn2.setOnClickListener { pick(arrayOf("audio/*")) { u -> soundUri = u.toString(); refreshFiles() } }
        soundBox.addView(sndTv2); soundBox.addView(sndBtn2); soundBox.addView(soundSec)
        refreshFiles()

        val sState = Spinner(this)
        sState.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Włącz", "Wyłącz", "Impuls"))
        sState.setSelection(when (a.state) { "on" -> 0; "off" -> 1; else -> 2 })
        val sec = field("Czas impulsu [s]", if (a.type == "usb" || a.type == "tuya") a.seconds.toString() else "1", true)
        val relayBox = vbox()
        relayBox.addView(sState); relayBox.addView(sec)

        sType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                usbBox.visibility = if (pos == 0) View.VISIBLE else View.GONE
                tuyaBox.visibility = if (pos == 1) View.VISIBLE else View.GONE
                popupBox.visibility = if (pos == 2) View.VISIBLE else View.GONE
                soundBox.visibility = if (pos == 3) View.VISIBLE else View.GONE
                relayBox.visibility = if (pos <= 1) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        for (v in listOf<View>(sType, usbBox, tuyaBox, popupBox, soundBox, relayBox)) box.addView(v)

        fun build(): Action {
            val t = when (sType.selectedItemPosition) { 1 -> "tuya"; 2 -> "popup"; 3 -> "sound"; else -> "usb" }
            return Action(
                type = t,
                state = when (sState.selectedItemPosition) { 0 -> "on"; 1 -> "off"; else -> "pulse" },
                seconds = (if (t == "sound") soundSec else sec).text.toString().replace(',', '.').toDoubleOrNull()
                    ?: (if (t == "sound") 0.0 else 1.0),
                channel = ch.text.toString().toIntOrNull() ?: 1,
                baud = baud.text.toString().toIntOrNull() ?: 9600,
                devId = devId.text.toString().trim(),
                ip = ip.text.toString().trim(),
                key = key.text.toString().trim(),
                dp = dp.text.toString().toIntOrNull() ?: 1,
                message = msg.text.toString().trim(),
                image = if (t == "popup") imageUri else "",
                sound = if (t == "popup" || t == "sound") soundUri else "",
                loop = loop.isChecked,
                autoClose = autoClose.text.toString().toIntOrNull() ?: 0
            )
        }

        val d = AlertDialog.Builder(this)
            .setTitle("Reakcja")
            .setView(ScrollView(this).also { it.addView(box) })
            .setPositiveButton("OK") { _, _ -> onOk(build()) }
            .setNeutralButton("Test", null)
            .setNegativeButton("Anuluj", null)
            .create()
        d.show()
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val act = build()
            thread {
                try {
                    Actions.run(applicationContext, act)
                    if (act.type != "popup") runOnUiThread { toast("Wykonano") }
                } catch (e: Exception) {
                    runOnUiThread { toast("Błąd: ${e.message}") }
                }
            }
        }
    }
}
