package com.battleroyale.wordgrid.engine

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Turns a stream of finger positions (in grid units: 1.0 = one cell, cell (x, y) is centred on
 * x + 0.5, y + 0.5) into a connected cell selection. Pure Kotlin so it can be tested off-device.
 *
 * - Movement between two touch events is sampled densely, so a fast finger still visits every
 *   cell it really crossed, in order (no guessing which cells were skipped).
 * - A cell only counts when the finger is inside its round "core" (radius [radius] cells), so
 *   cutting a corner or brushing a diagonal neighbour selects nothing.
 * - A straight diagonal drag never enters the core of an orthogonal neighbour, so when the finger
 *   reaches a core that is diagonal to the last selected cell, one bridging cell (a common
 *   orthogonal neighbour) is inserted first. Every step in [selected] stays left/right/up/down.
 */
class SelectionTracker(private val rows: Int, private val cols: Int, private val radius: Float = CORE_RADIUS) {
    var selected: List<Int> = emptyList()
        private set

    private var lastX = 0f
    private var lastY = 0f
    private var prevX = 0f
    private var prevY = 0f
    private var active = false

    fun down(x: Float, y: Float) {
        selected = emptyList()
        lastX = x; lastY = y; prevX = x; prevY = y; active = true
        touch(x, y)
    }

    fun move(x: Float, y: Float) {
        if (!active) return
        val dist = hypot(x - lastX, y - lastY)
        val steps = ceil(dist / STEP).toInt().coerceIn(1, 400)
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            touch(lastX + (x - lastX) * t, lastY + (y - lastY) * t)
        }
        lastX = x; lastY = y
    }

    fun clear() {
        selected = emptyList()
        active = false
    }

    private fun touch(fx: Float, fy: Float) {
        val px = prevX
        val py = prevY
        prevX = fx; prevY = fy
        val gx = floor(fx).toInt()
        val gy = floor(fy).toInt()
        if (gx !in 0 until cols || gy !in 0 until rows) return
        val dx = fx - gx - 0.5f
        val dy = fy - gy - 0.5f
        if (dx * dx + dy * dy > radius * radius) return
        val target = gy * cols + gx
        val cur = selected
        if (cur.isNotEmpty() && target !in cur) {
            val last = cur.last()
            val lx = last % cols
            val ly = last / cols
            if (abs(gx - lx) == 1 && abs(gy - ly) == 1) {
                // Diagonal step: bridge through the free common neighbour nearest the finger's previous
                // position; if both are already selected the touch is ignored (never a non-adjacent step).
                val bridge = listOf(ly * cols + gx, gy * cols + lx)
                    .filter { it !in cur }
                    .minByOrNull { b ->
                        val ddx = px - (b % cols + 0.5f)
                        val ddy = py - (b / cols + 0.5f)
                        ddx * ddx + ddy * ddy
                    } ?: return
                selected = WordValidator.extendSelection(
                    WordValidator.extendSelection(cur, bridge, rows * cols, cols), target, rows * cols, cols
                )
                return
            }
        }
        selected = WordValidator.extendSelection(cur, target, rows * cols, cols)
    }

    companion object {
        /** Radius (in cells) of the round core a finger must be inside for a cell to count. */
        const val CORE_RADIUS = 0.46f
        private const val STEP = 0.1f
    }
}
