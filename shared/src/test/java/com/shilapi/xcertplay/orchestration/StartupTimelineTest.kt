package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartupTimelineTest {
    private var now = 1_000L
    private val timeline = StartupTimeline { now }

    @Test fun reportsWiredMilestonesInPlanOrderWithMissingOnesAsDash() {
        timeline.begin(wireless = false)
        now += 120; timeline.onLog("wired iPhone discovered vid=0x5ac pid=0x12a8")
        now += 30; timeline.onLog("wired iPhone USB permission already granted")
        now += 400; timeline.onLog("wired USBMUX host opened")
        now += 50; timeline.mark("ncmOutReady")
        now += 3_000; timeline.onLog("airplay SETUP response streams=[]")
        now += 100
        val line = timeline.takeLine(mapOf("ncmProbeDrops" to "3"))!!
        assertEquals(
            "STARTUP_TIMING transport=wired usbVisible=120 perm=150 reenum=- usbmux=550 iap2Ready=- " +
                "authOk=- startSession=- ncmFirstIn=- ncmOutReady=600 tcp=- setup=3600 firstFrame=3700 " +
                "ncmProbeDrops=3",
            line,
        )
    }

    @Test fun reportsWirelessFieldsAndLabels() {
        timeline.begin(wireless = true)
        now += 700; timeline.mark("hotspotReady"); timeline.label("freqSource", "probe")
        now += 300; timeline.onLog("wireless RFCOMM connected address=AA")
        now += 10; timeline.onLog("wireless iAP2 CSM channel opened over RFCOMM")
        now += 5; timeline.onLog("wireless iap2 tx=0x5703 accessory-wifi-configuration")
        now += 90
        assertEquals(
            "STARTUP_TIMING transport=wireless hotspotReady=700 freqSource=probe rfcomm=1000 iap2Ready=1010 " +
                "authOk=- wifiCfg=1015 startSession=- tcp=- setup=- firstFrame=1105",
            timeline.takeLine(),
        )
    }

    @Test fun firstMarkWinsAndTheLineIsEmittedOncePerAttempt() {
        timeline.begin(wireless = false)
        now += 10; timeline.mark("perm")
        now += 10; timeline.mark("perm")
        assertEquals("20", timeline.takeLine()!!.substringAfter("firstFrame=").substringBefore(' '))
        assertNull(timeline.takeLine())
        timeline.begin(wireless = false)
        now += 5
        assertEquals("5", timeline.takeLine()!!.substringAfter("firstFrame=").substringBefore(' '))
    }

    @Test fun nothingIsReportedBeforeAnAttemptBegins() {
        timeline.mark("perm")
        assertNull(timeline.takeLine())
    }
}
