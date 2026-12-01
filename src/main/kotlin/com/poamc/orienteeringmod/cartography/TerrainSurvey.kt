package com.poamc.orienteeringmod.cartography

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Parsed `cartography.json`: scan region, materials and rendering options. */
@Serializable
internal data class SketchConfig(
    val regionNW: List<Int>, val regionSE: List<Int>, val maxairgap: Int,
    val ground: List<MaterialColor>, val foliage: List<MaterialColor> = emptyList(),
    val penetrate: List<String> = emptyList(), val emph: List<String> = emptyList(),
    val displaygap: List<String> = emptyList(), val decrease: Int = 0
) {
    fun region(): SketchRegion {
        require(maxairgap > 0) { "maxairgap 必须大于零" }
        require(regionNW.size == 2 && regionSE.size == 2) { "regionNW 和 regionSE 均须填写 [X, Z]" }
        require(regionNW.zip(regionSE).all { (a, b) -> a <= b && a >= -30000000 && b < 30000000 }) {
            "扫描边界必须按西北、东南顺序填写，且位于世界范围内"
        }
        return SketchRegion(regionNW[0] shr 4, regionNW[1] shr 4, regionSE[0] shr 4, regionSE[1] shr 4)
    }
}

/** One material rule from the config, e.g. `minecraft:grass_block` with an RGB color. */
@Serializable
internal data class MaterialColor(
    val material: String,
    @SerialName("R") val red: Int,
    @SerialName("G") val green: Int,
    @SerialName("B") val blue: Int,
) {
    fun argb(): Int {
        require(red in 0..255 && green in 0..255 && blue in 0..255) { "$material 的 RGB 分量须在 0–255 之间" }
        return (0xff shl 24) or (red shl 16) or (green shl 8) or blue
    }
}

/** Chunk-aligned scan bounds; `west/north` are inclusive chunk coordinates. */
internal data class SketchRegion(val west: Int, val north: Int, val east: Int, val south: Int) {
    val width = (east - west + 1) * 16
    val depth = (south - north + 1) * 16
    val originX = west * 16
    val originZ = north * 16

    fun cells(): Int {
        val count = width.toLong() * depth
        // Three sample arrays, an image and encoder buffers must fit alongside the running game.
        require(count <= Int.MAX_VALUE && count * 32 <= Runtime.getRuntime().maxMemory() / 2) {
            "扫描区域过大（${width}×${depth} 格），请缩小 cartography.json 中的范围"
        }
        return count.toInt()
    }
}

/** Precomputed colors and flags for one block type. */
internal data class TerrainMaterial(
    val ground: Int = 0, val canopy: Int = 0, val permeable: Boolean = false,
    val vegetation: Boolean = false, val emphasized: Boolean = false, val shadeGap: Boolean = false
) {
    fun groundColor(gap: Int, decrease: Int): Int {
        if (!shadeGap || ground == 0 || gap == 0) {
            return ground
        }
        val offset = decrease.toLong() * gap
        fun channel(shift: Int) = (((ground ushr shift and 255) - offset).coerceIn(0, 255).toInt() shl shift)
        return (0xff shl 24) or channel(16) or channel(8) or channel(0)
    }
}

/** Marker for columns where no ground was found. */
internal const val NO_HEIGHT = Int.MIN_VALUE

/**
 * Accumulates per-column terrain data for the scan region: ground color seen from below,
 * canopy color seen from above, and the highest non-vegetation Y.
 */
internal class TerrainSurvey(val region: SketchRegion, private val maxGap: Int, private val decrease: Int) {
    private val size = region.cells()
    val ground = IntArray(size)
    val foliage = IntArray(size)
    val heights = IntArray(size) { NO_HEIGHT }

    /**
     * Sample one column. The top-down pass finds the canopy and the first solid ground,
     * the bottom-up pass finds the ground color below the deepest air gap.
     */
    inline fun sample(index: Int, bottom: Int, top: Int, materialAt: (Int) -> TerrainMaterial) {
        var surface: TerrainMaterial? = null
        for (y in top downTo bottom) {
            val material = materialAt(y)
            if (material.permeable) {
                continue
            }
            if (surface == null) {
                surface = material
                foliage[index] = material.canopy.takeIf { it != 0 } ?: material.ground
            }
            if (!material.vegetation) {
                heights[index] = y
                break
            }
        }
        ground[index] = groundFromBelow(bottom, top, materialAt)
    }

    private inline fun groundFromBelow(bottom: Int, top: Int, materialAt: (Int) -> TerrainMaterial): Int {
        var last: TerrainMaterial? = null
        var gap = 0
        var lastGap = 0
        for (y in bottom..top) {
            val material = materialAt(y)
            if (material.emphasized) {
                return material.ground
            }
            if (!material.permeable) {
                last = material
                lastGap = gap.takeIf { it > 0 } ?: lastGap
                gap = 0
                continue
            }
            if (last != null && ++gap >= maxGap) {
                break
            }
        }
        return last?.groundColor(lastGap, decrease) ?: 0
    }
}
