package com.shilapi.xcertplay.transport

/** One CDC notification read from the NCM status (interrupt IN) endpoint. */
internal data class NcmStatusNotification(
    val requestType: Int,
    val notification: Int,
    val value: Int,
    val index: Int,
    val length: Int,
) {
    /** NetworkConnection (0x00) with wValue 0; null for every other notification. */
    val networkConnected: Boolean?
        get() = if (notification == NETWORK_CONNECTION) value != 0 else null

    fun describe(): String {
        val name = when (notification) {
            NETWORK_CONNECTION -> "NETWORK_CONNECTION " + if (value != 0) "CONNECTED" else "DISCONNECTED"
            CONNECTION_SPEED_CHANGE -> "CONNECTION_SPEED_CHANGE"
            RESPONSE_AVAILABLE -> "RESPONSE_AVAILABLE"
            else -> "UNKNOWN"
        }
        return "bmRequestType=0x%02x bNotification=0x%02x(%s) wValue=%d wIndex=%d wLength=%d"
            .format(requestType, notification, name, value, index, length)
    }

    companion object {
        const val NETWORK_CONNECTION = 0x00
        const val RESPONSE_AVAILABLE = 0x01
        const val CONNECTION_SPEED_CHANGE = 0x2a

        /** Parses the 8-byte CDC notification header; null when [bytes] is shorter. */
        fun parse(bytes: ByteArray, length: Int = bytes.size): NcmStatusNotification? {
            if (length < 8 || bytes.size < 8) return null
            fun u8(i: Int) = bytes[i].toInt() and 0xff
            fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
            return NcmStatusNotification(u8(0), u8(1), u16(2), u16(4), u16(6))
        }
    }
}
