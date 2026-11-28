package com.shilapi.xcertplay.orchestration

/** What the iPhone picker needs to know about a bonded Bluetooth device. */
internal data class BondedPhone(val address: String, val name: String?, val uuids: Set<String>)

/** The service record every iAP2 accessory-capable iPhone publishes in `BluetoothDevice.getUuids()`. */
internal const val IAP2_IPHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"

/**
 * Picks the bonded devices that may be the iPhone. With [preferIap2Uuid] (ECARX heads, where phones
 * often carry another name) the devices advertising the iAP2 UUID come first, followed by the other devices named
 * "iPhone" (no duplicates). Without it only the name decides, as upstream does. An empty result means the caller falls
 * back to "the only bonded device".
 */
internal fun wirelessIphoneCandidates(bonded: Collection<BondedPhone>, preferIap2Uuid: Boolean): List<BondedPhone> {
    if (preferIap2Uuid) {
        val byUuid = bonded.filter { phone -> phone.uuids.any { it.equals(IAP2_IPHONE_UUID, ignoreCase = true) } }
        val byName = bonded.filter { it.name?.contains("iPhone", ignoreCase = true) == true }
        return (byUuid + byName).distinctBy { it.address }
    }
    return bonded.filter { it.name?.contains("iPhone", ignoreCase = true) == true }
}
