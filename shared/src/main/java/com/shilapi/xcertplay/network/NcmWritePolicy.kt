package com.shilapi.xcertplay.network

/**
 * Chooses the bulk-OUT timeout for NCM writes.
 *
 * Before the iPhone opens its NCM data path the endpoint NAKs every packet, and a synchronous
 * bulkTransfer pins its buffer in a JNI critical section for the whole timeout, which stalls the
 * GC thread flip and every other USB transfer. Until one write succeeds the timeout is short and
 * the packet is dropped; afterwards a longer timeout absorbs ordinary back-pressure.
 */
class NcmWritePolicy(
    private val probeTimeoutMillis: Int = PROBE_TIMEOUT_MILLIS,
    private val readyTimeoutMillis: Int = READY_TIMEOUT_MILLIS,
) {
    @Volatile
    var ready: Boolean = false
        private set

    /** Number of writes that timed out before the first success. */
    @Volatile
    var probeDrops: Int = 0
        private set

    fun timeoutMillis(): Int = if (ready) readyTimeoutMillis else probeTimeoutMillis

    fun onResult(success: Boolean) {
        if (success) ready = true else if (!ready) probeDrops++
    }

    companion object {
        const val PROBE_TIMEOUT_MILLIS = 20
        const val READY_TIMEOUT_MILLIS = 500
    }
}
