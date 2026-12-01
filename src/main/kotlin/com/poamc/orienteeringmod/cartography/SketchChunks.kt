package com.poamc.orienteeringmod.cartography

import net.minecraft.SharedConstants
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ChunkMap
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LevelHeightAccessor
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.chunk.storage.SerializableChunkData
import java.util.concurrent.CompletableFuture

/** Reads chunk data for the survey, using loaded chunks first and region files otherwise. */
internal class SketchChunks(private val level: ServerLevel, private val palette: BlockPalette) {
    private val height = LevelHeightAccessor.create(level.minY, level.height)
    private val containers = level.palettedContainerFactory()
    private val storage = level.chunkSource.chunkMap
    private val fixContext =
        ChunkMap.getChunkDataFixContextTag(level.dimension(), level.chunkSource.generator.typeNameForDataFixer)
    private val version = SharedConstants.getCurrentVersion().dataVersion().version()

    /** Load the chunk's block sections, without loading or generating the chunk itself. */
    fun read(pos: ChunkPos): CompletableFuture<Columns> {
        val loaded = level.chunkSource.getChunkNow(pos.x, pos.z)
        if (loaded != null) {
            return CompletableFuture.completedFuture(Columns(loaded.sections))
        }
        // Reading region storage does not request a chunk ticket or advance world generation.
        return storage.read(pos).thenApplyAsync { saved ->
            val tag = saved.orElseThrow { IllegalArgumentException("区块 $pos 尚未生成，请先探索该区域") }
            decode(pos, tag)
        }
    }

    private fun decode(pos: ChunkPos, tag: CompoundTag): Columns {
        val upgraded = storage.upgradeChunkTag(tag, -1, fixContext.copy(), version)
        val data = SerializableChunkData.parse(height, containers, upgraded)
        require(data != null && data.chunkPos == pos && data.chunkStatus == ChunkStatus.FULL) {
            "区块 $pos 尚未完整生成或存档坐标有误"
        }
        val sections = arrayOfNulls<LevelChunkSection>(height.sectionsCount)
        for (section in data.sectionData) {
            val index = height.getSectionIndexFromSectionY(section.y)
            if (index in sections.indices) {
                sections[index] = section.chunkSection
            }
        }
        return Columns(sections)
    }

    /** A decoded chunk, trimmed to the range of sections that contain blocks. */
    inner class Columns(private val sections: Array<out LevelChunkSection?>) {
        private val first = sections.indexOfFirst { it != null && !it.hasOnlyAir() }
        private val last = sections.indexOfLast { it != null && !it.hasOnlyAir() }
        private val bottom = maxOf(height.minY, height.getSectionYFromSectionIndex(first) * 16)
        private val top = minOf(height.maxY, height.getSectionYFromSectionIndex(last) * 16 + 15)

        fun sample(survey: TerrainSurvey, pos: ChunkPos, column: Int) {
            val x = column and 15
            val z = column shr 4
            val region = survey.region
            val index = (pos.minBlockZ + z - region.originZ) * region.width + pos.minBlockX + x - region.originX
            survey.sample(index, bottom, top) { y ->
                val section = sections[height.getSectionIndex(y)]
                palette[section?.getBlockState(x, y and 15, z)?.block ?: Blocks.AIR]
            }
        }
    }
}
