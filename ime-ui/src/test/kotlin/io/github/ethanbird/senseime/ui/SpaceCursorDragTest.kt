package io.github.ethanbird.senseime.ui

import org.junit.Assert.*
import org.junit.Test

class SpaceCursorDragTest {
    @Test fun slopDirectionPointerAndRelease() {
        val drag = SpaceCursorDrag(1f)
        drag.begin(3, 100f, 100f)
        assertFalse(drag.move(3, 108f, 104f))
        assertFalse(drag.move(4, 135f, 100f))
        assertTrue(drag.move(3, 127f, 102f))
        assertEquals(2, drag.takeSteps())
        assertTrue(drag.move(3, 108f, 100f))
        assertEquals(-1, drag.takeSteps())
        assertFalse(drag.end(4))
        assertTrue(drag.end(3))
        assertFalse(drag.end(3))
        drag.begin(1, 0f, 0f)
        assertFalse(drag.move(1, 2f, -32f))
        assertFalse(drag.move(1, 55f, -32f))
        assertFalse(drag.end(1))
    }
}
