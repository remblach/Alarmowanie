package com.alarmowanie

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Action(
    val type: String = "usb",      // "usb" | "tuya"
    val state: String = "pulse",   // "on" | "off" | "pulse"
    val seconds: Double = 1.0,
    val channel: Int = 1,
    val baud: Int = 9600,
    val devId: String = "",
    val ip: String = "",
    val key: String = "",
    val dp: Int = 1,
    val message: String = "",
    val image: String = "",     // URI obrazu
    val sound: String = "",     // URI pliku audio
    val loop: Boolean = true,
    val autoClose: Int = 0
)

data class Rule(
    val name: String,
    val pattern: String,
    val enabled: Boolean = true,
    val cooldown: Double = 10.0,
    val actions: List<Action> = emptyList()
)

object Store {
    private const val P = "cfg"

    fun threshold(ctx: Context): Double =
        ctx.getSharedPreferences(P, 0).getFloat("threshold", 0.45f).toDouble()

    fun setThreshold(ctx: Context, v: Double) {
        ctx.getSharedPreferences(P, 0).edit().putFloat("threshold", v.toFloat()).apply()
    }

    fun load(ctx: Context): MutableList<Rule> {
        val out = mutableListOf<Rule>()
        try {
            val arr = JSONArray(ctx.getSharedPreferences(P, 0).getString("rules", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val acts = ArrayList<Action>()
                val aa = o.optJSONArray("actions") ?: JSONArray()
                for (j in 0 until aa.length()) {
                    val a = aa.getJSONObject(j)
                    acts.add(Action(
                        a.optString("type", "usb"), a.optString("state", "pulse"),
                        a.optDouble("seconds", 1.0), a.optInt("channel", 1), a.optInt("baud", 9600),
                        a.optString("devId"), a.optString("ip"), a.optString("key"), a.optInt("dp", 1),
                        a.optString("message"), a.optString("image"), a.optString("sound"),
                        a.optBoolean("loop", true), a.optInt("autoClose", 0)
                    ))
                }
                out.add(Rule(o.optString("name"), o.optString("pattern"), o.optBoolean("enabled", true),
                    o.optDouble("cooldown", 10.0), acts))
            }
        } catch (_: Exception) { }
        return out
    }

    fun save(ctx: Context, rules: List<Rule>) {
        val arr = JSONArray()
        for (r in rules) {
            val aa = JSONArray()
            for (a in r.actions) {
                aa.put(JSONObject().put("type", a.type).put("state", a.state).put("seconds", a.seconds)
                    .put("channel", a.channel).put("baud", a.baud).put("devId", a.devId)
                    .put("ip", a.ip).put("key", a.key).put("dp", a.dp)
                    .put("message", a.message).put("image", a.image).put("sound", a.sound)
                    .put("loop", a.loop).put("autoClose", a.autoClose))
            }
            arr.put(JSONObject().put("name", r.name).put("pattern", r.pattern).put("enabled", r.enabled)
                .put("cooldown", r.cooldown).put("actions", aa))
        }
        ctx.getSharedPreferences(P, 0).edit().putString("rules", arr.toString()).apply()
    }

    fun describe(a: Action): String {
        if (a.type == "popup") return "Okno alarmu: " + (a.message.ifEmpty { "ALARM" }).take(30) +
            (if (a.image.isNotEmpty()) " +obraz" else "") + (if (a.sound.isNotEmpty()) " +dźwięk" else "")
        if (a.type == "sound") return "Dźwięk (" + (if (a.seconds > 0) "${a.seconds}s" else "do końca") + ")"
        val st = when (a.state) { "on" -> "WŁ"; "off" -> "WYŁ"; else -> "impuls ${a.seconds}s" }
        return if (a.type == "usb") "USB kanał ${a.channel} $st" else "Tuya ${a.ip} $st"
    }

    private fun norm(p: String): String {
        val t = p.trim()
        return if (t.isNotEmpty() && t.all { it.isDigit() }) t.toLong().toString() else t
    }

    /** "1231" (adres lub komenda), "1234/1231" (adres/komenda), "*" = dowolne */
    fun matches(pattern: String, vals: List<Long>): Boolean {
        val parts = pattern.replace(',', '/').split('/').map { norm(it) }
        val v = vals.map { it.toString() }
        if (parts.size == 1) return parts[0] == "*" || v.contains(parts[0])
        for (i in parts.indices) {
            if (parts[i] == "*") continue
            if (i >= v.size || v[i] != parts[i]) return false
        }
        return true
    }
}
