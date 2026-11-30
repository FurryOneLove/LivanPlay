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

/** The one device among [phones] that carries the iAP2 service record, or null when none or several do. */
internal fun uniqueIap2Phone(phones: Collection<BondedPhone>): BondedPhone? =
    phones.filter { phone -> phone.uuids.any { it.equals(IAP2_IPHONE_UUID, ignoreCase = true) } }.singleOrNull()

/** Cached SDP records only; fetchUuidsWithSdp would disturb a live link. */
internal fun android.bluetooth.BluetoothDevice.toBondedPhone(): BondedPhone = BondedPhone(
    address,
    try { name } catch (_: SecurityException) { null },
    try {
        uuids.orEmpty().mapTo(mutableSetOf()) { it.toString() }
    } catch (_: SecurityException) {
        emptySet()
    },
)

/** True when one of [bonded] may be the iPhone (iAP2 record or "iPhone" in the name). Never throws. */
fun hasBondedIphone(bonded: Collection<android.bluetooth.BluetoothDevice>, preferIap2Uuid: Boolean): Boolean =
    runCatching { wirelessIphoneCandidates(bonded.map { it.toBondedPhone() }, preferIap2Uuid).isNotEmpty() }.getOrDefault(false)

/**
 * Addresses (upper case) of the bonded devices the wireless start may pick as the iPhone: the iAP2 record or an
 * "iPhone" name first, else the only bonded device. Never throws.
 */
fun wirelessIphoneAddresses(bonded: Collection<android.bluetooth.BluetoothDevice>, preferIap2Uuid: Boolean): Set<String> =
    runCatching {
        val candidates = wirelessIphoneCandidates(bonded.map { it.toBondedPhone() }, preferIap2Uuid)
        val addresses = if (candidates.isNotEmpty()) candidates.map { it.address } else bonded.singleOrNull()?.address?.let(::listOf).orEmpty()
        addresses.mapTo(linkedSetOf()) { it.uppercase() }
    }.getOrDefault(emptySet())

/**
 * Addresses (upper case) of the bonded devices that look like an iPhone: the iAP2 record or "iPhone" in the name.
 * Unlike [wirelessIphoneAddresses] a lone unrelated bonded device is not a candidate, because this decides what
 * may start CarPlay by itself. Never throws.
 */
fun bondedIphoneCandidateAddresses(bonded: Collection<android.bluetooth.BluetoothDevice>, preferIap2Uuid: Boolean): Set<String> =
    runCatching {
        wirelessIphoneCandidates(bonded.map { it.toBondedPhone() }, preferIap2Uuid)
            .mapTo(linkedSetOf()) { it.address.uppercase() }
    }.getOrDefault(emptySet())
