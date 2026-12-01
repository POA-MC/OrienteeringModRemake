package com.poamc.orienteeringmod.client

import com.poamc.orienteeringmod.game.NavigationState
import com.poamc.orienteeringmod.race.requireFileName
import com.poamc.orienteeringmod.race.writeAtomically
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** One append-only journal per runner and start. An export reads exactly the requested prefix. */
/** Follows the selected run, switches journal files on a new attempt and renders the track PNG. */
internal object RaceTrack {
    private val logger = LoggerFactory.getLogger("orienteeringmod.track")
    private val exports =
        Executors.newSingleThreadExecutor { task -> Thread(task, "Orienteering track PNG").apply { isDaemon = true } }
    private var path: Path? = null
    private var stream: DataOutputStream? = null
    private var lastTick: Long? = null
    private var failed = false

    private fun journal(state: NavigationState, player: UUID) = FabricLoader.getInstance().configDir
        .resolve("orienteering/${state.round}/$player/${state.attempt}.bin")

    /** Point the journal at this attempt and sample or export as the state requests. */
    fun select(client: Minecraft, state: NavigationState) {
        val player = client.player ?: return
        val file = journal(state, player.uuid)
        if (file != path) {
            close()
            path = file
        }
        if (state.has(NavigationState.RUNNING) && !player.isDeadOrDying) {
            sample(player.level().gameTime, player.x, player.z)
        } else {
            closeStream()
        }
        if (state.has(NavigationState.EXPORT)) {
            export(client, file, state.match)
        }
    }

    /** Append one X/Z sample, at most once every 10 ticks. */
    fun sample(tick: Long, x: Double, z: Double) {
        val file = path ?: return
        val previous = lastTick
        if (failed || !x.isFinite() || !z.isFinite() || (previous != null && tick - previous in 0..9)) {
            return
        }
        try {
            val output = stream ?: open(file).also { stream = it }
            output.writeDouble(x)
            output.writeDouble(z)
            output.flush()
            lastTick = tick
        } catch (error: IOException) {
            failed = true
            logger.warn("无法记录轨迹 {}", file, error)
            closeStream()
        }
    }

    private fun open(file: Path): DataOutputStream {
        Files.createDirectories(file.parent)
        val channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        // A process that stopped between coordinates may have left a partial final point.
        val length = channel.size() / 16 * 16
        channel.truncate(length).position(length)
        return DataOutputStream(java.nio.channels.Channels.newOutputStream(channel).buffered())
    }

    fun close() {
        closeStream()
        path = null
        failed = false
        lastTick = null
    }

    private fun closeStream() {
        try {
            stream?.close()
        } catch (error: IOException) {
            logger.warn("保存轨迹失败", error)
        } finally {
            stream = null
        }
    }

    private fun export(client: Minecraft, file: Path, match: String) {
        val connection = client.connection
        exports.execute {
            val message = exportMessage(file, match)
            client.execute { client.player?.takeIf { client.connection === connection }?.sendSystemMessage(message) }
        }
    }

    private fun exportMessage(file: Path, match: String): Component {
        return try {
            val name = "${requireFileName(match)}_track.png"
            val output = FabricLoader.getInstance().gameDir.resolve(".orienteering").resolve(name)
            if (TrackImage.write(file, output)) {
                Component.translatable("orienteeringmod.track.saved", name)
            } else {
                Component.translatable("orienteeringmod.track.empty")
            }
        } catch (error: Exception) {
            logger.warn("无法导出比赛 {} 的轨迹", match, error)
            Component.translatable("orienteeringmod.track.error")
        }
    }

}

/** Renders a binary track journal to a transparent PNG, colored by movement speed. */
private object TrackImage {
    private inline fun points(file: Path, count: Long, visit: (Double, Double) -> Unit) {
        DataInputStream(Files.newInputStream(file).buffered()).use { input ->
            var remaining = count
            while (remaining > 0) {
                readPoint(input, visit)
                remaining--
            }
        }
    }

    private inline fun readPoint(input: DataInputStream, visit: (Double, Double) -> Unit) {
        val x = input.readDouble()
        val z = input.readDouble()
        if (x in -3.1e7..3.1e7 && z in -3.1e7..3.1e7) {
            visit(x, z)
        }
    }

    /** Draw the journal into [output]; returns false when there are no samples yet. */
    fun write(file: Path, output: Path): Boolean {
        if (!Files.isRegularFile(file)) {
            return false
        }
        val count = Files.size(file) / 16
        val bounds = java.awt.geom.Rectangle2D.Double()
        var first = true
        points(file, count) { x, z ->
            if (first) {
                bounds.setRect(x, z, 0.0, 0.0)
                first = false
            }
            bounds.add(x, z)
        }
        if (first) {
            return false
        }
        val scale = minOf(1.0, 2048.0 / (maxOf(bounds.width, bounds.height) + 11))
        val width = ceil((bounds.width + 11) * scale).toInt()
        val height = ceil((bounds.height + 11) * scale).toInt()
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val pen = image.createGraphics()
        var previousX = Double.NaN
        var previousZ = Double.NaN
        try {
            points(file, count) { x, z ->
                val speed = (2 * hypot(x - previousX, z - previousZ)).takeIf(Double::isFinite) ?: 0.0
                pen.color = Color.getHSBColor((speed.coerceIn(0.0, 12.0) / 20).toFloat(), 0.9f, 0.85f)
                val pixelX = ((x - bounds.x + 5) * scale).roundToInt().coerceIn(0, width - 1)
                val pixelZ = ((z - bounds.y + 5) * scale).roundToInt().coerceIn(0, height - 1)
                pen.fillRect(pixelX, pixelZ, 2, 2)
                previousX = x
                previousZ = z
            }
        } finally {
            pen.dispose()
        }
        ByteArrayOutputStream().use { bytes ->
            ImageIO.write(image, "png", bytes)
            writeAtomically(output, bytes.toByteArray())
        }
        return true
    }
}
