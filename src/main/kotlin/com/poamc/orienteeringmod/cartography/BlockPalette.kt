package com.poamc.orienteeringmod.cartography

import net.minecraft.core.Registry
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.tags.TagKey
import net.minecraft.world.level.block.Block
import java.util.IdentityHashMap

/** Maps each block to its [TerrainMaterial], resolving material names, tags and legacy aliases. */
internal class BlockPalette(private val blocks: Registry<Block>, config: SketchConfig) {
    private val materials = IdentityHashMap<Block, TerrainMaterial>()

    init {
        val ground = colors(config.ground)
        val foliage = colors(config.foliage)
        val permeable = blockSet(config.penetrate)
        val emphasized = blockSet(config.emph)
        val shaded = blockSet(config.displaygap)
        val vegetation = blockSet(listOf("leaves", "log", "tallgrass", "double_plant", "vine"))
        for (block in blocks) {
            materials[block] = TerrainMaterial(
                ground[block] ?: 0, foliage[block] ?: 0, block.defaultBlockState().isAir || block in permeable,
                block in foliage || block in vegetation, block in emphasized, block in shaded
            )
        }
    }

    operator fun get(block: Block): TerrainMaterial = materials.getValue(block)

    private fun colors(rules: List<MaterialColor>): Map<Block, Int> {
        val colors = mutableMapOf<Block, Int>()
        for ((names, color) in rules.map { expand(it.material) to it.argb() }.sortedBy { it.first.priority }) {
            for (block in resolve(names)) {
                colors[block] = color
            }
        }
        return colors
    }

    private fun blockSet(rules: List<String>) = rules.flatMap { resolve(expand(it)) }.toSet()

    private fun resolve(selector: Selector): List<Block> = selector.names.flatMap { name ->
        val id = requireNotNull(Identifier.tryParse(name.removePrefix("#"))) { "无效的制图方块名：$name" }
        if (name.startsWith('#')) {
            val tag = TagKey.create(Registries.BLOCK, id)
            blocks.get(tag).orElseThrow { IllegalArgumentException("未知制图方块标签：$name") }.map { it.value() }
        } else {
            listOf(blocks.get(id).orElseThrow { IllegalArgumentException("未知制图方块：$name") }.value())
        }
    }

    private data class Selector(val priority: Int, val names: List<String>)

    private fun expand(name: String): Selector {
        if (name.startsWith('#')) {
            return Selector(0, listOf(name))
        }
        val key = name.removePrefix("minecraft:")
        val replacements = legacyNames[key] ?: return Selector(2, listOf(name))
        val priority = if (replacements.first().startsWith('#')) {
            0
        } else {
            1
        }
        return Selector(priority, replacements)
    }

    private companion object {
        val legacyNames = mapOf(
            "grass" to listOf("grass_block"), "grass_path" to listOf("dirt_path"),
            "leaves" to listOf("#minecraft:leaves"), "leaves2" to listOf("acacia_leaves", "dark_oak_leaves"),
            "log" to listOf("#minecraft:logs"), "log2" to listOf("acacia_log", "dark_oak_log"),
            "tallgrass" to listOf("short_grass", "fern"),
            "double_plant" to listOf("sunflower", "lilac", "tall_grass", "large_fern", "rose_bush", "peony"),
            "flowing_water" to listOf("water"), "flowing_lava" to listOf("lava"),
            "planks" to listOf("#minecraft:planks"), "wool" to listOf("#minecraft:wool"),
            "snow_layer" to listOf("snow"), "yellow_flower" to listOf("dandelion"),
        )
    }
}
