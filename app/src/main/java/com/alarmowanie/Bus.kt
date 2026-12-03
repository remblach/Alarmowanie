package com.alarmowanie

import android.os.Handler
import android.os.Looper

data class CallRow(
    val time: String,
    val vals: List<Long>,
    val digits: List<String>,
    val fired: List<String>
)

/** Prosta wymiana danych miedzy serwisem a ekranem. Wszystko modyfikowane w watku glownym. */
object Bus {
    interface Listener {
        fun onLevel(rms: Double, tone: Int)
        fun onCall(row: CallRow)
        fun onStatus(s: String)
    }

    val main = Handler(Looper.getMainLooper())
    val history = ArrayList<CallRow>()
    @Volatile var running = false
    @Volatile var listener: Listener? = null
}
