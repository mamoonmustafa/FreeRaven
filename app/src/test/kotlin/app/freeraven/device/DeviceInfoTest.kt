package app.freeraven.device

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceInfoTest {
    private fun gb(v: Double) = (v * 1024 * 1024 * 1024).toLong()

    @Test fun reportedRamRoundsUpToMarketedTier() {
        assertEquals(16, DeviceInfo.ramTierGb(gb(14.6))) // typical 16 GB OnePlus 12 report
        assertEquals(16, DeviceInfo.ramTierGb(gb(15.4)))
        assertEquals(12, DeviceInfo.ramTierGb(gb(11.1)))
        assertEquals(24, DeviceInfo.ramTierGb(gb(22.8)))
        assertEquals(8, DeviceInfo.ramTierGb(gb(7.4)))
    }

    @Test fun exactAndOversizedValues() {
        assertEquals(16, DeviceInfo.ramTierGb(gb(16.0)))
        assertEquals(24, DeviceInfo.ramTierGb(gb(40.0)))
    }

    @Test fun snapdragonNames() {
        assertEquals("Snapdragon 8 Gen 3", DeviceInfo.socName("QTI", "SM8650"))
        assertEquals("QTI SM9999", DeviceInfo.socName("QTI", "SM9999"))
    }
}
