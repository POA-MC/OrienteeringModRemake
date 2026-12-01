package com.poamc.orienteeringmod.cartography

import java.awt.Color
import java.awt.Graphics2D
import java.awt.geom.Line2D
import java.awt.geom.Point2D
import java.awt.image.BufferedImage

/** Draws 5-block contour lines and the colored elevation legend onto the survey images. */
internal object TerrainImages {
    const val CONTOUR = 0xff965f32.toInt()
    const val NO_DATA = 0xffd9d9d9.toInt()

    /** Overlay contour lines every 5 blocks of height. */
    fun contours(image: BufferedImage, survey: TerrainSurvey) {
        val graphics = image.createGraphics()
        try {
            graphics.color = Color(CONTOUR)
            for (z in 0 until image.height - 1) {
                contourRow(graphics, survey.heights, image.width, z)
            }
        } finally {
            graphics.dispose()
        }
    }

    private fun contourRow(graphics: Graphics2D, heights: IntArray, width: Int, z: Int) {
        val corners = IntArray(4)
        for (x in 0 until width - 1) {
            val i = z * width + x
            corners[0] = heights[i]
            corners[1] = heights[i + 1]
            corners[2] = heights[i + width + 1]
            corners[3] = heights[i + width]
            val low = corners.min()
            if (low == NO_HEIGHT) {
                continue
            }
            for (y in (Math.floorDiv(low, 5) + 1) * 5..corners.max() step 5) {
                drawCrossing(graphics, x, z, corners, y)
            }
        }
    }

    private val dx = intArrayOf(0, 1, 1, 0)
    private val dz = intArrayOf(0, 0, 1, 1)

    private fun drawCrossing(g: Graphics2D, x: Int, z: Int, heights: IntArray, level: Int) {
        val hits = ArrayList<Point2D.Double>(4)
        for (a in heights.indices) {
            val b = (a + 1) % 4
            if ((heights[a] >= level) == (heights[b] >= level)) {
                continue
            }
            val fraction = (level - heights[a]).toDouble() / (heights[b] - heights[a])
            hits.add(Point2D.Double(x + dx[a] + fraction * (dx[b] - dx[a]), z + dz[a] + fraction * (dz[b] - dz[a])))
        }
        if (hits.size == 4 && (heights.average() >= level) != (heights[0] >= level)) {
            hits.add(hits.removeFirst())
        }
        for (i in hits.indices step 2) {
            g.draw(Line2D.Double(hits[i], hits[i + 1]))
        }
    }

    /** Build the elevation map plus its color legend. */
    fun elevation(survey: TerrainSurvey): BufferedImage {
        val region = survey.region
        val low = survey.heights.asSequence().filter { it != NO_HEIGHT }.minOrNull() ?: 0
        val high = survey.heights.max().coerceAtLeast(low)
        val colors = elevationColors(low, high)
        val columns = (colors.size + 31) / 32
        val legendWidth = maxOf(220, columns * 70 + 16)
        val w = region.width + legendWidth
        val h = maxOf(region.depth, 86 + 15 * minOf(32, colors.size))
        require(w.toLong() * h <= minOf(Int.MAX_VALUE.toLong(), Runtime.getRuntime().maxMemory() / 12)) {
            "高程图及其图例超出可用内存，请缩小扫描范围"
        }
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, w, h)
            drawHeights(image, survey, low, colors)
            drawLegend(g, region, low, colors, survey.heights.any { it != NO_HEIGHT })
        } finally {
            g.dispose()
        }
        return image
    }

    private fun elevationColors(low: Int, high: Int): IntArray {
        val used = mutableSetOf<Int>()
        return IntArray(high - low + 1) { index ->
            val t = index.toFloat() / maxOf(1, high - low)
            var color = Color.HSBtoRGB(0.62f - 0.58f * t, 0.64f, 0.63f + 0.33f * t)
            while (color == NO_DATA || !used.add(color)) {
                color = (0xff shl 24) or ((color + 1) and 0xffffff)
            }
            color
        }
    }

    private fun drawHeights(image: BufferedImage, survey: TerrainSurvey, low: Int, colors: IntArray) {
        val width = survey.region.width
        val row = IntArray(width)
        for (z in 0 until survey.region.depth) {
            for (x in row.indices) {
                val y = survey.heights[z * width + x]
                row[x] = colors.getOrElse(y - low) { NO_DATA }
            }
            image.setRGB(0, z, width, 1, row, 0, width)
        }
    }

    private fun drawLegend(g: Graphics2D, region: SketchRegion, low: Int, colors: IntArray, hasData: Boolean) {
        val left = region.width + 8
        g.color = Color.BLACK
        g.drawString("Ground elevation (Y)", left, 16)
        g.drawString("X  ${region.originX} .. ${region.originX + region.width - 1}", left, 32)
        g.drawString("Z  ${region.originZ} .. ${region.originZ + region.depth - 1}", left, 47)
        legendKey(g, left, 64, NO_DATA, "No ground")
        if (!hasData) {
            return
        }
        for (i in colors.indices) {
            val key = colors.lastIndex - i
            legendKey(g, left + (i / 32) * 70, 83 + (i % 32) * 15, colors[key], (low + key).toString())
        }
    }

    private fun legendKey(g: Graphics2D, x: Int, y: Int, color: Int, label: String) {
        g.color = Color(color)
        g.fillRect(x, y - 10, 14, 11)
        g.color = Color.BLACK
        g.drawString(label, x + 19, y)
    }
}
