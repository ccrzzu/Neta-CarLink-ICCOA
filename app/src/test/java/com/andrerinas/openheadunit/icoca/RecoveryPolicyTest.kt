package com.andrerinas.openheadunit.icoca

import org.junit.Assert.*
import org.junit.Test

class RecoveryPolicyTest {
    @Test fun rotationsAndRepeatedResizesHaveAFixedDeadline() {
        assertEquals(120L, RecoveryPolicy.bindDelay(0, false))
        assertEquals(700L, RecoveryPolicy.bindDelay(0, true))
        assertEquals(30L, RecoveryPolicy.bindDelay(670, false))
        assertEquals(0L, RecoveryPolicy.bindDelay(800, true))
    }

    @Test fun blackFrameOverridesReadyCallback() {
        assertFalse(RecoveryPolicy.hasPicture(intArrayOf(0, 0xff080808.toInt())))
        assertFalse(RecoveryPolicy.visible(false, true, true))
    }

    @Test fun staticMapDoesNotNeedAnSdkCallback() {
        val map = intArrayOf(0, 0xff008080.toInt())
        repeat(3) { assertTrue(RecoveryPolicy.visible(RecoveryPolicy.hasPicture(map), false, true)) }
    }

    @Test fun unavailablePixelCopyFallsBackToReady() {
        assertTrue(RecoveryPolicy.visible(null, true, true))
        assertFalse(RecoveryPolicy.visible(null, false, true))
        assertFalse(RecoveryPolicy.visible(true, true, false))
    }

    @Test fun firstMissDoesNotInterruptVideo() {
        val policy = RecoveryPolicy()
        assertEquals(RecoveryPolicy.Action.CHECK_AGAIN, policy.sample(false))
        assertEquals(RecoveryPolicy.Action.DONE, policy.sample(true))
    }

    @Test fun persistentBlackOnlyRebindsTwice() {
        val policy = RecoveryPolicy()
        val actions = List(10) { policy.sample(false) }
        assertEquals(2, actions.count { it == RecoveryPolicy.Action.REBIND })
        assertEquals(RecoveryPolicy.Action.GIVE_UP, actions[5])
        assertEquals(RecoveryPolicy.Action.GIVE_UP, actions.last())
    }

    @Test fun temporaryChannelStopIsCancelledByReady() {
        val monitor = RecoveryPolicy.Monitor()
        val ok = RecoveryPolicy.Monitor.Signal.OK
        assertEquals(ok, monitor.channel(0, false))
        assertEquals(ok, monitor.channel(1400, true))
        assertEquals(ok, monitor.channel(2000, false))
        assertEquals(ok, monitor.channel(3499, false))
        assertEquals(RecoveryPolicy.Monitor.Signal.VERIFY_CHANNEL, monitor.channel(3500, false))
    }

    @Test fun staticImageDoesNotTriggerBlackRecovery() {
        val monitor = RecoveryPolicy.Monitor()
        val signals = List(12) { monitor.frame(intArrayOf(0xabcdef), false) }
        assertEquals(1, signals.count { it == RecoveryPolicy.Monitor.Signal.STATIC })
        assertFalse(signals.contains(RecoveryPolicy.Monitor.Signal.VERIFY_BLACK))
    }

    @Test fun textureUpdatesPreventStallWarning() {
        val monitor = RecoveryPolicy.Monitor()
        repeat(12) {
            assertEquals(RecoveryPolicy.Monitor.Signal.OK, monitor.frame(intArrayOf(0xabcdef), true))
        }
    }

    @Test fun consecutiveBlackSamplesRaiseOnlyOneAlarmUntilVideoReturns() {
        val monitor = RecoveryPolicy.Monitor()
        val signals = listOf(0, 255, 0, 0, 0, 0, 255, 0, 0).map {
            monitor.frame(intArrayOf(it), false)
        }
        assertEquals(listOf(3, 8), signals.indices.filter {
            signals[it] == RecoveryPolicy.Monitor.Signal.VERIFY_BLACK
        })
    }

    @Test fun surfaceFallbackHasFiveAttempts() {
        assertEquals((0..4).toList(), (0..10).filter { RecoveryPolicy.retrySurface(it) })
    }

    @Test fun missingSamplesAloneNeverInterruptAnActiveCast() {
        val policy = RecoveryPolicy()
        repeat(2) { assertEquals(RecoveryPolicy.Action.CHECK_AGAIN, policy.evaluate(null, false, true)) }
        assertEquals(RecoveryPolicy.Action.GIVE_UP, policy.evaluate(null, false, true))
    }

    @Test fun stalePictureCannotHideStoppedChannel() {
        val policy = RecoveryPolicy()
        assertEquals(RecoveryPolicy.Action.CHECK_AGAIN, policy.evaluate(true, true, false))
        assertEquals(RecoveryPolicy.Action.REBIND, policy.evaluate(true, true, false))
    }

    @Test fun cooldownDoesNotSpendEitherRetry() {
        val policy = RecoveryPolicy()
        repeat(2) {
            assertEquals(RecoveryPolicy.Action.CHECK_AGAIN, policy.sample(false))
            repeat(5) { assertEquals(RecoveryPolicy.Action.DEFER, policy.sample(false, false)) }
            assertEquals(RecoveryPolicy.Action.REBIND, policy.sample(false))
        }
        assertEquals(RecoveryPolicy.Action.CHECK_AGAIN, policy.sample(false))
        assertEquals(RecoveryPolicy.Action.GIVE_UP, policy.sample(false))
    }

    @Test fun goodFrameDuringCooldownCancelsRebind() {
        val policy = RecoveryPolicy()
        policy.evaluate(false, false, true, false)
        assertEquals(RecoveryPolicy.Action.DEFER, policy.evaluate(false, false, true, false))
        assertEquals(RecoveryPolicy.Action.DONE, policy.evaluate(true, false, true, false))
    }
}
