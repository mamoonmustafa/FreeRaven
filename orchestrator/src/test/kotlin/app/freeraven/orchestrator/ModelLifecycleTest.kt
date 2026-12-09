package app.freeraven.orchestrator

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelLifecycleTest {
    /** Runs pending background work (backgroundScope jobs are not run by advanceUntilIdle). */
    private fun TestScope.settle() { advanceTimeBy(1_000L); runCurrent() }

    private class Rig(scope: TestScope, minutes: Int = 0) {
        val busy = MutableStateFlow(false)
        var loads = 0
        var frees = 0
        val core = ModelLifecycleCore(scope.backgroundScope, busy, { loads++ }, { frees++ }, { minutes })
    }

    @Test fun loadsOnOpenAndFreesOnClose() = runTest {
        val r = Rig(this)
        r.core.appOpened(); settle()
        assertEquals(1, r.loads)
        r.core.appClosed(); settle()
        assertEquals(1, r.frees)
    }

    @Test fun minimizingKeepsTheModelByDefault() = runTest {
        val r = Rig(this, minutes = 0)
        r.core.appOpened(); settle()
        r.core.appBackgrounded(); advanceTimeBy(24 * 3_600_000L); settle()
        assertEquals(0, r.frees)
        r.core.appForegrounded(); settle()
        assertEquals(1, r.loads) // still loaded: no reload
    }

    @Test fun optionalTimerFreesAfterMinimizedAndComingBackCancelsIt() = runTest {
        val r = Rig(this, minutes = 10)
        r.core.appOpened(); settle()
        r.core.appBackgrounded(); advanceTimeBy(5 * 60_000L)
        r.core.appForegrounded(); advanceTimeBy(20 * 60_000L); settle()
        assertEquals(0, r.frees)
        r.core.appBackgrounded(); advanceTimeBy(11 * 60_000L); settle()
        assertEquals(1, r.frees)
        r.core.appForegrounded(); settle()
        assertEquals(2, r.loads) // freed while away, so it reloads
    }

    @Test fun closingWhileBusyWaitsForTheTaskToFinish() = runTest {
        val r = Rig(this)
        r.core.appOpened(); settle()
        r.busy.value = true
        r.core.appClosed(); advanceTimeBy(60_000L)
        assertEquals(0, r.frees)
        r.busy.value = false; settle()
        assertEquals(1, r.frees)
    }

    @Test fun reopeningBeforeTheTaskEndsCancelsTheRelease() = runTest {
        val r = Rig(this)
        r.core.appOpened(); settle()
        r.busy.value = true
        r.core.appClosed(); advanceTimeBy(1_000L)
        r.core.appOpened(); settle()
        r.busy.value = false; settle()
        assertEquals(0, r.frees)
    }

    @Test fun openThenForegroundedLoadsOnce() = runTest {
        val r = Rig(this)
        r.core.appOpened(); r.core.appForegrounded(); settle()
        assertEquals(1, r.loads)
    }

    @Test fun lowMemoryFreesWhenIdle() = runTest {
        val r = Rig(this)
        r.core.appOpened(); settle()
        r.core.lowMemory(); settle()
        assertEquals(1, r.frees)
    }
}
