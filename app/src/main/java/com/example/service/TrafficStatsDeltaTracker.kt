package com.example.service

/**
 * Pure TrafficStats delta tracker that safely tracks Download (RX) and Upload (TX)
 * independently, handling TrafficStats.UNSUPPORTED (-1L), late baseline availability,
 * pausing while hotspot isn't active, and per-direction counter resets/wraps by clamping to >= 0.
 */
class TrafficStatsDeltaTracker {
    private var lastTxTotal: Long? = null
    private var lastRxTotal: Long? = null

    var accumulatedTxBytes: Long = 0L
        private set
    var accumulatedRxBytes: Long = 0L
        private set
    var isAccumulating: Boolean = true
        private set

    val accumulatedDeltaBytes: Long
        get() = safeAdd(accumulatedRxBytes, accumulatedTxBytes)

    fun reset(
        txBytes: Long = UNSUPPORTED,
        rxBytes: Long = UNSUPPORTED,
        accumulating: Boolean = true
    ) {
        accumulatedTxBytes = 0L
        accumulatedRxBytes = 0L
        isAccumulating = accumulating
        if (txBytes >= 0L && rxBytes >= 0L) {
            lastTxTotal = txBytes
            lastRxTotal = rxBytes
        } else {
            lastTxTotal = null
            lastRxTotal = null
        }
    }

    fun setAccumulating(
        accumulating: Boolean,
        txBytes: Long = UNSUPPORTED,
        rxBytes: Long = UNSUPPORTED,
        resetIfPausing: Boolean = false
    ) {
        if (!accumulating) {
            isAccumulating = false
            if (resetIfPausing) {
                accumulatedTxBytes = 0L
                accumulatedRxBytes = 0L
                lastTxTotal = null
                lastRxTotal = null
            }
            return
        }
        if (!isAccumulating) {
            isAccumulating = true
            if (txBytes >= 0L && rxBytes >= 0L) {
                lastTxTotal = txBytes
                lastRxTotal = rxBytes
            } else {
                lastTxTotal = null
                lastRxTotal = null
            }
        }
    }

    fun sample(txBytes: Long, rxBytes: Long): Long {
        if (!isAccumulating) return accumulatedDeltaBytes
        if (txBytes < 0L || rxBytes < 0L) return accumulatedDeltaBytes

        val prevTx = lastTxTotal
        val prevRx = lastRxTotal
        if (prevTx == null && prevRx == null) {
            lastTxTotal = txBytes
            lastRxTotal = rxBytes
            return accumulatedDeltaBytes
        }

        if (prevTx != null && txBytes >= prevTx) {
            accumulatedTxBytes = safeAdd(accumulatedTxBytes, txBytes - prevTx)
        }
        if (prevRx != null && rxBytes >= prevRx) {
            accumulatedRxBytes = safeAdd(accumulatedRxBytes, rxBytes - prevRx)
        }

        lastTxTotal = txBytes
        lastRxTotal = rxBytes
        return accumulatedDeltaBytes
    }

    companion object {
        const val UNSUPPORTED = -1L

        private fun safeAdd(a: Long, b: Long): Long {
            val safeA = a.coerceAtLeast(0L)
            val safeB = b.coerceAtLeast(0L)
            return if (Long.MAX_VALUE - safeA >= safeB) safeA + safeB else Long.MAX_VALUE
        }

        fun combineValidBytes(txBytes: Long, rxBytes: Long): Long? {
            if (txBytes < 0L || rxBytes < 0L) return null
            return safeAdd(txBytes, rxBytes)
        }

        fun clampDelta(startBytes: Long, endBytes: Long): Long {
            if (startBytes < 0L || endBytes < 0L || endBytes < startBytes) return 0L
            return endBytes - startBytes
        }
    }
}
