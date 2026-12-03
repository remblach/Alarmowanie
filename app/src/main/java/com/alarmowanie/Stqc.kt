package com.alarmowanie

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** STQC / DSP-50: 5 tonow, ton 4 = powtorzenie poprzedniej cyfry, cyfry w systemie 4. */
object Stqc {
    val FREQS = doubleArrayOf(980.0, 1197.0, 1446.0, 1795.0, 2105.0)
    const val MIN_BLOCKS = 3   // 60 ms
    const val GAP_BLOCKS = 8   // 160 ms ciszy = koniec grupy
    const val END_BLOCKS = 30  // 600 ms ciszy = koniec wywolania

    fun decode(tones: List<Int>): Pair<Long, String> {
        var prev = 0
        var v = 0L
        val sb = StringBuilder()
        for (t in tones) {
            val d = if (t == 4) prev else t
            sb.append(d); prev = d; v = v * 4 + d
        }
        return Pair(v, sb.toString())
    }
}

class StqcDecoder(rate: Int, private val onCall: (List<List<Int>>) -> Unit) {
    val n = rate / 50  // blok 20 ms
    @Volatile var threshold = 0.45
    @Volatile var minRms = 0.008
    @Volatile var rms = 0.0

    private val cs = Array(5) { k -> DoubleArray(n) { cos(2 * PI * Stqc.FREQS[k] * it / rate) } }
    private val sn = Array(5) { k -> DoubleArray(n) { sin(2 * PI * Stqc.FREQS[k] * it / rate) } }
    private val hist = IntArray(3) { -1 }
    private var hCount = 0
    private var runLab = -1
    private var runLen = 0
    private var cur = ArrayList<Int>()
    private var groups = ArrayList<List<Int>>()

    /** x ma dokladnie n probek (-1..1). Zwraca numer tonu 0..4 albo -1. */
    fun feed(x: FloatArray): Int {
        var e = 0.0
        for (v in x) e += v * v
        rms = sqrt(e / x.size)
        var lab = -1
        if (rms >= minRms) {
            var best = -1
            var bp = 0.0
            for (k in 0..4) {
                var c = 0.0
                var s = 0.0
                val ck = cs[k]
                val sk = sn[k]
                for (i in x.indices) { c += x[i] * ck[i]; s += x[i] * sk[i] }
                val p = c * c + s * s
                if (p > bp) { bp = p; best = k }
            }
            if (best >= 0 && 2 * bp / (x.size * e) >= threshold) lab = best
        }
        hist[0] = hist[1]; hist[1] = hist[2]; hist[2] = lab
        if (hCount < 3) hCount++
        if (hCount == 3) step(if (hist[0] == hist[2]) hist[0] else hist[1])
        return lab
    }

    private fun step(lab: Int) {
        if (lab == runLab) runLen++ else { endRun(); runLab = lab; runLen = 1 }
        if (lab == -1) {
            if (runLen == Stqc.GAP_BLOCKS) endGroup()
            if (runLen == Stqc.END_BLOCKS) endCall()
        }
    }

    private fun endRun() {
        if (runLab != -1 && runLen >= Stqc.MIN_BLOCKS) cur.add(runLab)
    }

    private fun endGroup() {
        if (cur.size >= 4) groups.add(cur)
        cur = ArrayList()
    }

    private fun endCall() {
        endGroup()
        if (groups.isNotEmpty()) {
            val g = groups
            groups = ArrayList()
            onCall(g)
        }
    }
}
