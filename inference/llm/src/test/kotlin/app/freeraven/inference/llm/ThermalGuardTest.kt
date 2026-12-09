package app.freeraven.inference.llm

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalGuardTest {
    @Test fun coolPhoneNeverWaits() {
        assertEquals(0L, ThermalGuard.pauseFor(PowerManager.THERMAL_STATUS_NONE))
        assertEquals(0L, ThermalGuard.pauseFor(PowerManager.THERMAL_STATUS_MODERATE))
    }

    @Test fun veryHotSlowsDownAndCriticalStops() {
        assertTrue(ThermalGuard.pauseFor(PowerManager.THERMAL_STATUS_SEVERE) > 0)
        val stopped = runCatching { ThermalGuard.pauseFor(PowerManager.THERMAL_STATUS_CRITICAL) }.exceptionOrNull()
        assertTrue(stopped is LlamaException && stopped.message!!.contains("too hot"))
    }
}
