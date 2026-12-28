package com.rinwave.media3.usershader.internal.adaptive

import kotlin.test.*

class QualityRecoveryTest {
    private val recovery = QualityRecovery<String>(firstWaitNs = 90)

    private fun goUp() {
        recovery.undoStep()
        recovery.switchedUp()
    }

    @Test fun nothingReturnsWithoutAnOverload() = assertNull(recovery.waitNs)

    @Test fun theLatestStepReturnsFirst() {
        recovery.stepDown(setOf("best"))
        recovery.stepDown(setOf("good"))
        assertEquals(setOf("best", "good"), recovery.leftOut)
        goUp()
        assertEquals(setOf("best"), recovery.leftOut)
        assertEquals(90, recovery.waitNs)
        goUp()
        assertEquals(emptySet(), recovery.leftOut)
        assertNull(recovery.waitNs)
    }

    @Test fun failedReturnsWaitLongerAndThenStop() {
        recovery.stepDown(setOf("best"))
        for (wait in listOf(90L, 180L, 360L)) {
            assertEquals(wait, recovery.waitNs)
            goUp()
            recovery.stepDown(setOf("best"))
        }
        assertNull(recovery.waitNs)
        assertEquals(setOf("best"), recovery.leftOut)
    }

    @Test fun onlyAnOverloadAfterAReturnIsAFailure() {
        recovery.stepDown(setOf("best"))
        recovery.stepDown(setOf("good"))
        assertEquals(90, recovery.waitNs)
        goUp()
        recovery.stepDown(setOf("good"))
        recovery.stepDown(setOf("light"))
        assertEquals(180, recovery.waitNs)
        // Nothing heavier fits, so nothing was tried.
        recovery.undoStep()
        recovery.stepDown(setOf("light"))
        assertEquals(180, recovery.waitNs)
    }

    @Test fun forgettingAllowsEverythingAgain() {
        recovery.stepDown(setOf("best"))
        goUp()
        recovery.stepDown(setOf("best"))
        recovery.forget()
        assertEquals(emptySet(), recovery.leftOut)
        assertNull(recovery.waitNs)
        recovery.stepDown(setOf("best"))
        assertEquals(90, recovery.waitNs)
    }
}
