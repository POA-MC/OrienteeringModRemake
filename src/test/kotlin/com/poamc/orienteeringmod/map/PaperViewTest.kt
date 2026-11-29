package com.poamc.orienteeringmod.map

import kotlin.test.Test
import kotlin.test.assertEquals

class PaperViewTest {
    private fun assertPoint(expected: PaperPoint, actual: PaperPoint) {
        assertEquals(expected.x, actual.x, 1e-10)
        assertEquals(expected.y, actual.y, 1e-10)
    }

    @Test
    fun zoomAndDragKeepTheSelectedFeatureUnderTheCursorAfterEveryQuarterTurn() {
        repeat(4) { turns ->
            val view = PaperView(301, 205)
            view.rotate(turns)
            view.scroll(PaperPoint.CENTER, 6.0)
            val from = PaperPoint(.64, .37)
            val to = PaperPoint(.32, .65)
            val feature = view.textureAt(from)
            view.scroll(from, 2.0)
            assertPoint(feature, view.textureAt(from))
            view.drag(from, to)
            assertPoint(feature, view.textureAt(to))
        }
    }

    @Test
    fun wideAndTallSheetsFitAtOneAndFillThePaperWhenEnlarged() {
        for ((width, height) in listOf(400 to 100, 100 to 400)) {
            val view = PaperView(width, height)
            view.drag(PaperPoint.CENTER, PaperPoint(10.0, 10.0))
            assertPoint(PaperPoint(0.0, 0.0), view.textureAt(PaperPoint(0.0, 0.0)))
            view.scroll(PaperPoint.CENTER, 30.0)
            assertEquals(32.0, view.zoom)
            view.drag(PaperPoint.CENTER, PaperPoint(-100.0, -100.0))
            val edge = view.textureAt(PaperPoint(1.0, 1.0))
            assertEquals(.5 + .5 * width / maxOf(width, height), edge.x, 1e-10)
            assertEquals(.5 + .5 * height / maxOf(width, height), edge.y, 1e-10)
            view.scroll(PaperPoint.CENTER, -100.0)
            assertEquals(1.0, view.zoom)
            assertPoint(PaperPoint.CENTER, view.textureAt(PaperPoint.CENTER))
        }
    }
}
