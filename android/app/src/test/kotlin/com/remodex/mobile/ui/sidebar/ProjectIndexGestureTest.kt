package com.remodex.mobile.ui.sidebar

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.IntSize
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectIndexGestureTest {
    private class TouchTrace(positions: List<Offset>) : AwaitPointerEventScope {
        override val density = 1f
        override val fontScale = 1f
        override val size = IntSize(44, 300)
        override val viewConfiguration = object : ViewConfiguration {
            override val touchSlop = 8f
            override val longPressTimeoutMillis = 500L
            override val doubleTapTimeoutMillis = 300L
            override val doubleTapMinTimeMillis = 40L
        }
        val changes = positions.mapIndexed { i, position ->
            PointerInputChange(
                id = PointerId(1), uptimeMillis = i * 16L, position = position,
                pressed = i != positions.lastIndex, previousUptimeMillis = (i - 1) * 16L,
                previousPosition = positions.getOrNull(i - 1) ?: position, previousPressed = i != 0,
                isInitiallyConsumed = false,
            )
        }
        private var next = 0
        override val currentEvent get() = PointerEvent(listOf(changes[(next - 1).coerceAtLeast(0)]))
        override suspend fun awaitPointerEvent(pass: PointerEventPass): PointerEvent {
            assertEquals(PointerEventPass.Main, pass)
            return PointerEvent(listOf(changes[next++]))
        }
        val taps = mutableListOf<Float>()
        val drags = mutableListOf<Float>()
        fun replay() {
            val run: suspend AwaitPointerEventScope.() -> Unit = {
                trackProjectIndexGesture({ taps += it }, { drags += it })
            }
            var done = false
            run.startCoroutine(this, Continuation(EmptyCoroutineContext) { it.getOrThrow(); done = true })
            assertTrue(done)
        }
    }

    @Test fun leftSwipeDoesNotConsumeDrawerMovementOrChangeProject() {
        val trace = TouchTrace(listOf(Offset(22f, 30f), Offset(19f, 31f), Offset(5f, 34f), Offset(-80f, 55f)))
        trace.replay()
        assertTrue(trace.changes.none { it.isConsumed })
        assertTrue(trace.taps.isEmpty() && trace.drags.isEmpty())
    }

    @Test fun smallJitterSelectsOnlyOnRelease() {
        val trace = TouchTrace(listOf(Offset(20f, 30f), Offset(16f, 32f), Offset(16f, 32f)))
        trace.replay()
        assertEquals(listOf(30f), trace.taps)
        assertTrue(trace.drags.isEmpty())
        assertFalse(trace.changes.first().isConsumed)
        assertTrue(trace.changes.last().isConsumed)
    }

    @Test fun verticalDragLocksToIndexUntilUp() {
        val trace = TouchTrace(listOf(Offset(20f, 30f), Offset(17f, 45f), Offset(-15f, 60f), Offset(-15f, 60f)))
        trace.replay()
        assertEquals(listOf(45f, 60f), trace.drags)
        assertTrue(trace.taps.isEmpty())
        assertTrue(trace.changes.drop(1).all { it.isConsumed })
    }

    @Test fun parentCancellationDoesNotTurnIntoATap() {
        val trace = TouchTrace(listOf(Offset(20f, 30f), Offset(19f, 42f), Offset(19f, 42f)))
        trace.changes[1].consume()
        trace.replay()
        assertTrue(trace.taps.isEmpty() && trace.drags.isEmpty())
    }
}
