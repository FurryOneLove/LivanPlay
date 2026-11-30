package com.shilapi.xcertplay.privileged

import org.junit.Assert.assertEquals
import org.junit.Test

class RootStatusTest {
    @Test fun noSuIsMissingWhateverWasStored() {
        assertEquals(RootAvailability.MISSING, RootStatus.classify(suExists = false, granted = true, denied = false))
    }

    @Test fun aRefusedRequestIsRefusedEvenWithAnOldGrant() {
        assertEquals(RootAvailability.REFUSED, RootStatus.classify(true, granted = false, denied = true))
        assertEquals(RootAvailability.REFUSED, RootStatus.classify(true, granted = true, denied = true))
    }

    @Test fun anOpenedSessionIsAvailableAndNothingYetIsUnknown() {
        assertEquals(RootAvailability.AVAILABLE, RootStatus.classify(true, granted = true, denied = false))
        assertEquals(RootAvailability.UNKNOWN, RootStatus.classify(true, granted = false, denied = false))
    }
}
