package com.poamc.orienteeringmod.map

import kotlin.math.pow

/** Coordinates in the square paper, with the origin at its upper left. */
data class PaperPoint(val x: Double, val y: Double) {
    operator fun plus(other: PaperPoint) = PaperPoint(x + other.x, y + other.y)
    operator fun minus(other: PaperPoint) = PaperPoint(x - other.x, y - other.y)
    operator fun div(scale: Double) = PaperPoint(x / scale, y / scale)

    fun rotated(turns: Int): PaperPoint = when (Math.floorMod(turns, 4)) {
        1 -> {
            PaperPoint(-y, x)
        }

        2 -> {
            PaperPoint(-x, -y)
        }

        3 -> {
            PaperPoint(y, -x)
        }

        else -> {
            this
        }
    }

    companion object {
        val CENTER = PaperPoint(0.5, 0.5)
    }
}

/** A square paper view: pan, zoom and rotation shared by both hands and the inspect screen. */
class PaperView(width: Int, height: Int) {
    private val side = maxOf(width, height)

    // Use the same integer padding as the uploaded texture, including odd image dimensions.
    private val imageStart =
        PaperPoint(((side - width) / 2).toDouble(), ((side - height) / 2).toDouble()) / side.toDouble()
    private val imageEnd = imageStart + PaperPoint(width.toDouble(), height.toDouble()) / side.toDouble()
    private var center = PaperPoint.CENTER
    var zoom = 1.0
        private set
    var turns = 0
        private set

    fun rotate(steps: Int) {
        turns = Math.floorMod(turns + steps, 4)
    }

    /** Map a paper coordinate to texture coordinates for the current zoom and rotation. */
    fun textureAt(paper: PaperPoint) = center + (paper - PaperPoint.CENTER).rotated(-turns) / zoom

    /** Zoom around [paper], keeping the pointed-at texture position under the cursor. */
    fun scroll(paper: PaperPoint, steps: Double) {
        val anchor = textureAt(paper)
        zoom = (zoom * 1.25.pow(steps)).coerceIn(1.0, 32.0)
        moveCenter(center + (anchor - textureAt(paper)))
    }

    /** Drag the paper by the difference between two paper coordinates. */
    fun drag(from: PaperPoint, to: PaperPoint) {
        moveCenter(center + (from - to).rotated(-turns) / zoom)
    }

    private fun moveCenter(candidate: PaperPoint) {
        fun clamp(value: Double, start: Double, end: Double): Double {
            val radius = 0.5 / zoom
            if (radius * 2 >= end - start) {
                return ((start + end) * 0.5).coerceIn(radius, 1.0 - radius)
            }
            return value.coerceIn(start + radius, end - radius)
        }
        center = PaperPoint(clamp(candidate.x, imageStart.x, imageEnd.x), clamp(candidate.y, imageStart.y, imageEnd.y))
    }
}
