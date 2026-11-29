package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessIphoneCandidatesTest {
    private val renamed = BondedPhone("AA", "Ilya", setOf(IAP2_IPHONE_UUID.uppercase()))
    private val named = BondedPhone("BB", "My iPhone", emptySet())
    private val other = BondedPhone("CC", "Headphones", setOf("0000110b-0000-1000-8000-00805f9b34fb"))

    @Test fun uuidComesFirstThenNameOnIhu() {
        assertEquals(listOf(renamed, named), wirelessIphoneCandidates(listOf(named, renamed, other), true))
    }

    @Test fun deviceWithUuidAndNameIsListedOnce() {
        val both = BondedPhone("DD", "iPhone 15", setOf(IAP2_IPHONE_UUID))
        assertEquals(listOf(both, named), wirelessIphoneCandidates(listOf(named, both), true))
    }

    @Test fun nameIsUsedWhenNoUuidKnown() {
        assertEquals(listOf(named), wirelessIphoneCandidates(listOf(named, other), true))
    }

    @Test fun upstreamOrderIgnoresUuid() {
        assertEquals(listOf(named), wirelessIphoneCandidates(listOf(named, renamed, other), false))
    }

    @Test fun nothingMatchingYieldsEmpty() {
        assertEquals(emptyList<BondedPhone>(), wirelessIphoneCandidates(listOf(other), true))
    }

    @Test fun uniqueIap2PhonePicksOnlyAnUnambiguousUuidHolder() {
        val a = BondedPhone("A", "Phone", setOf(IAP2_IPHONE_UUID))
        val b = BondedPhone("B", "iPhone", emptySet())
        val c = BondedPhone("C", "iPhone", setOf(IAP2_IPHONE_UUID.uppercase()))
        assertEquals(a, uniqueIap2Phone(listOf(a, b)))
        assertEquals(null, uniqueIap2Phone(listOf(a, c)))
        assertEquals(null, uniqueIap2Phone(listOf(b)))
    }
}
