package com.poamc.orienteeringmod.cartography

import com.poamc.orienteeringmod.game.RaceServer
import com.poamc.orienteeringmod.game.tell
import com.poamc.orienteeringmod.race.raceJson
import com.poamc.orienteeringmod.race.requireFileName
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ChunkPos
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** Runs `/ORT sketch` as an incremental job driven by server ticks. */
internal object TerrainSketch {
    private val logger = LoggerFactory.getLogger("orienteeringmod.cartography")
    private var job: SurveyJob? = null

    fun register() {
        ServerTickEvents.END_SERVER_TICK.register(::tick)
        ServerLifecycleEvents.SERVER_STOPPING.register { stop() }
    }

    /** Validate the world state, read `cartography.json` and queue a survey job. */
    fun start(player: ServerPlayer): String {
        val level = player.level()
        val server = level.server
        require(server.isSingleplayer && !server.isPublished) { "制图只允许在未开放局域网的单机世界使用" }
        require(RaceServer.active == null) { "已加载赛事，不能制图" }
        require(job == null) { "已有制图任务正在进行" }
        val directory = RaceServer.storage(server).root.resolve(requireFileName(server.worldData.levelName))
        val path = directory.resolve("cartography.json")
        require(Files.isRegularFile(path)) { "找不到制图配置：$path" }
        val config = raceJson.decodeFromString<SketchConfig>(Files.readString(path))
        val region = config.region()
        val palette = BlockPalette(level.registryAccess().lookupOrThrow(Registries.BLOCK), config)
        val survey = TerrainSurvey(region, config.maxairgap, config.decrease)
        job = SurveyJob(player.uuid, survey, SketchChunks(level, palette), directory)
        return "开始制图（${region.width}×${region.depth} 格），输出目录：$directory"
    }

    private fun tick(server: MinecraftServer) {
        val task = job ?: return
        val player = server.playerList.getPlayer(task.owner)
        try {
            require(player != null && !server.isPublished && RaceServer.active == null) { "已离开单机世界或载入赛事，制图已取消" }
            if (task.advance()) {
                job = null
                player.tell("Export complete：${SketchExport.names.joinToString("、")}")
            }
        } catch (e: Exception) {
            val cause = (e as? CompletionException)?.cause ?: e
            logger.warn("制图失败：{}", cause.toString())
            player?.tell("制图未完成：${cause.message}")
            stop()
        }
    }

    private fun stop() {
        job?.cancel()
        job = null
    }
}

/** Tracks scan progress across ticks, sampling a limited number of columns per tick. */
private class SurveyJob(
    val owner: UUID, private val survey: TerrainSurvey, private val chunks: SketchChunks, private val directory: Path
) {
    private val region = survey.region
    private var pos = ChunkPos(region.west, region.north)
    private var column = 0
    private var reading: CompletableFuture<SketchChunks.Columns>? = null
    private var writing: CompletableFuture<SketchExport>? = null

    @Volatile
    private var cancelled = false

    /** Advance by roughly 3 ms of sampling; returns true once the export has been published. */
    fun advance(): Boolean {
        val export = writing
        if (export != null) {
            return publishWhenReady(export)
        }
        if (pos.z > region.south) {
            writing = CompletableFuture.supplyAsync { SketchExport.prepare(directory, survey) { cancelled } }
            return false
        }
        val pending = reading ?: chunks.read(pos).also { reading = it }
        val current = pending.getNow(null) ?: return false
        val deadline = System.nanoTime() + 3_000_000L
        do {
            current.sample(survey, pos, column++)
        } while (column < 256 && System.nanoTime() < deadline)
        if (column == 256) {
            nextChunk()
        }
        return false
    }

    private fun nextChunk() {
        reading = null
        column = 0
        pos = if (pos.x == region.east) {
            ChunkPos(region.west, pos.z + 1)
        } else {
            ChunkPos(pos.x + 1, pos.z)
        }
    }

    private fun publishWhenReady(future: CompletableFuture<SketchExport>): Boolean {
        val ready = future.getNow(null) ?: return false
        writing = null
        ready.use { it.publish() }
        return true
    }

    fun cancel() {
        cancelled = true
        writing?.thenAccept { it.close() }
    }
}
