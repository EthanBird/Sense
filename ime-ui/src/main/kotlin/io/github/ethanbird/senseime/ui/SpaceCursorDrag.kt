package io.github.ethanbird.senseime.ui

import kotlin.math.abs

/** The first axis to cross slop owns the gesture. AI activation cancels ordinary touches. */
internal class SpaceCursorDrag(density: Float) {
    private val step = 13f * density
    private var id = -1
    private var origin = 0f
    private var top = 0f
    private var dragging = false
    private var steps = 0

    fun begin(pointer: Int, x: Float, y: Float) {
        if (id != -1) return
        id = pointer
        origin = x
        top = y
    }

    fun move(pointer: Int, x: Float, y: Float): Boolean {
        if (id != pointer) return false
        val dx = x - origin
        if (!dragging) {
            if (abs(y - top) >= step && abs(y - top) >= abs(dx)) {
                clear()
                return false
            }
            if (abs(dx) < step) return false
            dragging = true
        }
        steps = (dx / step).toInt().coerceIn(-6, 6)
        origin += steps * step
        return true
    }

    fun takeSteps(): Int = steps.also { steps = 0 }
    fun end(pointer: Int): Boolean {
        if (pointer != id) return false
        return dragging.also { clear() }
    }

    fun clear() { id = -1; dragging = false; steps = 0 }
}
