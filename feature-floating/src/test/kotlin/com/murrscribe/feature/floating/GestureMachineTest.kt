package com.murrscribe.feature.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hold semantics (owner, 2026-12-29): drift while holding must never
 * cancel or drag; release = done; cancel only via a far deliberate pull.
 * Units are px: slop 36 (bubble-drag intent), cancel pull 80.
 */
class GestureMachineTest {

    private fun machine() = GestureMachine(350, 36f, 80f)

    private fun GestureMachine.down(at: Long = 1_000, recording: Boolean = false) {
        onDown(at, 0f, 0f, recording, null)
    }

    private fun GestureMachine.holdStart() {
        assertEquals(GestureMachine.Action.START, onTime(1_350).action)
    }

    @Test
    fun holdDriftWithinForgivenessReleaseStops() {
        val m = machine()
        m.down()
        m.holdStart()
        assertEquals(GestureMachine.Action.NONE, m.onMove(1_400, 60f, 0f).action)
        assertFalse(m.isCancelArmed())
        assertFalse(m.isDragging())
        assertEquals(GestureMachine.Action.STOP, m.onUp(1_600, 60f, 0f).action)
    }

    @Test
    fun holdReleaseBeyondCancelPullCancels() {
        val m = machine()
        m.down()
        m.holdStart()
        m.onMove(1_400, 100f, 0f)
        assertTrue(m.isCancelArmed())
        assertEquals(GestureMachine.Action.CANCEL, m.onUp(1_600, 100f, 0f).action)
    }

    @Test
    fun holdPullFarThenBackDisarmsAndReleaseStops() {
        val m = machine()
        m.down()
        m.holdStart()
        m.onMove(1_400, 100f, 0f)
        assertTrue(m.isCancelArmed())
        m.onMove(1_500, 10f, 0f)
        assertFalse(m.isCancelArmed())
        assertEquals(GestureMachine.Action.STOP, m.onUp(1_600, 10f, 0f).action)
    }

    @Test
    fun preHoldDriftBeyondSlopIsBubbleDragNotStart() {
        val m = machine()
        m.down()
        m.onMove(1_100, 50f, 0f)
        assertTrue(m.isDragging())
        assertEquals(GestureMachine.Action.NONE, m.onTime(1_400).action)
        assertEquals(GestureMachine.Action.NONE, m.onUp(1_500, 50f, 0f).action)
    }

    @Test
    fun preHoldSmallDriftStillStartsAtThreshold() {
        val m = machine()
        m.down()
        m.onMove(1_100, 20f, 0f)
        assertFalse(m.isDragging())
        m.holdStart()
        assertEquals(GestureMachine.Action.STOP, m.onUp(1_600, 20f, 0f).action)
    }

    @Test
    fun tapToggleUnchanged() {
        val m = machine()
        m.down()
        assertEquals(GestureMachine.Action.START, m.onUp(1_100, 0f, 0f).action)
        // Second press (toggle-stop) well after the guard window.
        m.down(at = 2_000, recording = true)
        assertEquals(GestureMachine.Action.STOP, m.onUp(2_100, 0f, 0f).action)
    }

    @Test
    fun toggleStopPressFarReleaseCancelsInstead() {
        val m = machine()
        m.down()
        assertEquals(GestureMachine.Action.START, m.onUp(1_100, 0f, 0f).action)
        m.down(at = 2_000, recording = true)
        m.onMove(2_050, 0f, -100f)
        assertTrue(m.isCancelArmed())
        assertEquals(GestureMachine.Action.CANCEL, m.onUp(2_100, 0f, -100f).action)
    }

    @Test
    fun holdNeverDragsBubble() {
        val m = machine()
        m.down()
        m.holdStart()
        for (x in listOf(10f, 40f, 79f, 120f, 40f)) {
            m.onMove(1_400, x, 0f)
            assertFalse("bubble drag must never arm while holding (x=$x)", m.isDragging())
        }
        m.onUp(1_600, 40f, 0f)
    }
}
