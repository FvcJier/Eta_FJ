package io.github.mangi.eta.ui.components.chat

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDeckMotionStateTest {
    @Test
    fun loopingDeckKeepsMovingPastBothEndsAndMapsToTheOppositePage() {
        val deck = ChatDeckMotionState(initialPage = 5, lastPage = 5, loop = true)
        deck.startDrag()
        deck.dragBy(0.82f)
        assertEquals(5.82f, deck.position, 0.0001f)
        val next = chatDeckReleasePage(deck.position, 0f, origin = 5, lastPage = 5, looping = true)
        assertEquals(6, next)
        assertEquals(0, deck.pageAt(next))

        deck.jumpTo(0)
        deck.startDrag()
        deck.dragBy(-0.83f)
        val previous = chatDeckReleasePage(deck.position, 0f, origin = 0, lastPage = 5, looping = true)
        assertEquals(-1, previous)
        assertEquals(5, deck.pageAt(previous))
    }

    @Test
    fun dragTracksDisplacementAndResistsBeyondAnEdgeInBothDirections() {
        assertEquals(2.20f, chatDeckDragPosition(2.08f, 0.12f, 5), 0.0001f)
        assertEquals(-0.032f, chatDeckDragPosition(0.05f, -0.15f, 5), 0.0001f)
        assertEquals(5.032f, chatDeckDragPosition(4.95f, 0.15f, 5), 0.0001f)
        assertEquals(0f, chatDeckDragPosition(-0.032f, 0.032f, 5), 0.0001f)
    }

    @Test
    fun fastReleaseAdvancesFromTheSameShortSwipeWhereSlowReleaseReturns() {
        assertEquals(2, chatDeckReleasePage(2.14f, 0.35f, origin = 2, lastPage = 5))
        assertEquals(3, chatDeckReleasePage(2.14f, 2.5f, origin = 2, lastPage = 5))
        assertEquals(1, chatDeckReleasePage(1.86f, -2.5f, origin = 2, lastPage = 5))
        assertEquals(5, chatDeckReleasePage(5.12f, 4f, origin = 5, lastPage = 5))
    }

    @Test
    fun releaseKeepsMomentumAndOvershootsBeforeSettling() {
        fun motion(velocity: Float) = TargetBasedAnimation(
            animationSpec = chatDeckSpring(velocity),
            typeConverter = Float.VectorConverter,
            initialValue = 0.18f,
            targetValue = 1f,
            initialVelocityVector = AnimationVector1D(velocity),
        )

        val slow = motion(0.4f)
        val fast = motion(3.2f)
        assertTrue(fast.getValueFromNanos(35_000_000) > slow.getValueFromNanos(35_000_000) + 0.08f)
        val peak = (0L..500L step 5L).maxOf { fast.getValueFromNanos(it * 1_000_000L) }
        assertTrue("Expected a visible overshoot, got $peak", peak > 1.13f)
        assertEquals(1f, fast.getValueFromNanos(fast.durationNanos), 0.002f)
    }

    @Test
    fun imageSearchSpringSettlesWithLessThanFourPercentOvershoot() {
        val motion = TargetBasedAnimation(
            animationSpec = chatDeckSpring(1.92f, gentle = true),
            typeConverter = Float.VectorConverter,
            initialValue = 0.18f,
            targetValue = 1f,
            initialVelocityVector = AnimationVector1D(1.92f),
        )
        val peak = (0L..500L step 5L).maxOf { motion.getValueFromNanos(it * 1_000_000L) }
        assertTrue("The image search spring overshot to $peak", peak <= 1.04f)
        assertEquals(1f, motion.getValueFromNanos(motion.durationNanos), 0.002f)
    }
}
