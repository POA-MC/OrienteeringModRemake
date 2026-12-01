package com.poamc.orienteeringmod.client

import com.poamc.orienteeringmod.OrienteeringMod.id
import com.poamc.orienteeringmod.game.CheckpointEntity
import com.poamc.orienteeringmod.game.NavigationState
import com.poamc.orienteeringmod.game.RaceTools
import com.poamc.orienteeringmod.game.Station
import com.poamc.orienteeringmod.game.Stations
import com.poamc.orienteeringmod.race.formatRaceTime
import com.poamc.orienteeringmod.race.writeAtomically
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.util.Properties
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Client HUD: race clock, compass, target block names and the saved compass preferences. */
internal object RaceHud {
    private enum class Corner(val right: Boolean, val bottom: Boolean) {
        TOP_RIGHT(true, false), TOP_LEFT(false, false), BOTTOM_LEFT(false, true), BOTTOM_RIGHT(true, true)
    }

    private const val COMPASS_SIZE = 64
    private const val COMPASS_MARGIN = 5
    private const val LABEL_RADIUS = 20
    private const val HOTBAR_HALF_WIDTH_WITH_OFFHAND = 120
    private const val HOTBAR_HEIGHT = 23
    private val compassDial = id("hud/compass_dial")
    private val compassRose = id("hud/compass_rose")
    private val settings = FabricLoader.getInstance().configDir.resolve("orienteering-client.cfg")
    private val logger = LoggerFactory.getLogger("orienteeringmod.hud")
    private var corner = Corner.BOTTOM_RIGHT
    private var visible = true
    private var state = NavigationState.EMPTY
    private var syncTick = 0L

    fun register() {
        RaceTools.registerClient { state.has(NavigationState.RUNNING) }
        loadSettings()
        ClientPlayNetworking.registerGlobalReceiver(NavigationState.TYPE) { update, context ->
            val client = context.client()
            state = update
            syncTick = client.level?.gameTime ?: 0
            if (state.match.isEmpty()) {
                RaceTrack.close()
            } else {
                RaceTrack.select(client, state)
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            state = NavigationState.EMPTY
            RaceTrack.close()
        }
        ClientTickEvents.END_CLIENT_TICK.register tick@{ client ->
            val player = client.player ?: return@tick
            if (state.has(NavigationState.RUNNING) && !player.isDeadOrDying) {
                RaceTrack.sample(player.level().gameTime, player.x, player.z)
            }
        }
        HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, id("navigation")) { graphics, _ ->
            draw(
                graphics
            )
        }
    }

    private fun loadSettings() {
        if (!Files.isRegularFile(settings)) {
            return
        }
        try {
            val properties = Properties()
            Files.newBufferedReader(settings).use(properties::load)
            corner = Corner.entries.find { it.name == properties.getProperty("compassPosition") } ?: Corner.BOTTOM_RIGHT
            visible = properties.getProperty("compassVisible", "true").toBooleanStrictOrNull() ?: true
        } catch (error: IOException) {
            logger.warn("无法读取指北针设置", error)
        }
    }

    fun moveCompass() {
        corner = Corner.entries[(corner.ordinal + 1) % Corner.entries.size]
        saveSettings()
    }

    fun toggleCompass() {
        visible = !visible
        saveSettings()
    }

    private fun saveSettings() {
        try {
            writeAtomically(settings, "compassPosition=${corner.name}\ncompassVisible=$visible\n".toByteArray())
        } catch (error: IOException) {
            logger.warn("无法保存指北针设置", error)
        }
    }

    /** Draw the clock, compass and the name of the aimed station. */
    private fun draw(graphics: GuiGraphicsExtractor) {
        val client = Minecraft.getInstance()
        val level = client.level ?: return
        val target = target(client)
        if (target != null && client.gui.screen() == null) {
            val y = graphics.guiHeight() / 2 + 10
            graphics.centeredText(client.font, target, graphics.guiWidth() / 2, y, -1)
        }
        if (state.has(NavigationState.SCORE_CLOCK)) {
            val elapsed = state.elapsedTicks + (level.gameTime - syncTick).coerceAtLeast(0)
            val clock = Component.translatable("orienteeringmod.time", formatRaceTime(elapsed / 2))
            val y = if (client.gui.screen() is MapInspectionScreen) {
                27
            } else {
                5
            }
            graphics.centeredText(client.font, clock, graphics.guiWidth() / 2, y, -1)
        }
        if (visible && state.has(NavigationState.COMPASS)) {
            compass(graphics, client)
        }
    }

    /** Label for the station under the crosshair, including its control code when numbered. */
    private fun target(client: Minecraft): Component? {
        val hit = client.hitResult as? BlockHitResult ?: return null
        val level = client.level ?: return null
        if (hit.type != HitResult.Type.BLOCK) {
            return null
        }
        val block = level.getBlockState(hit.blockPos)
        return when (Stations.kind(block)) {
            Station.START, Station.FINISH -> {
                block.block.name
            }

            Station.CHECKPOINT -> {
                val code = (level.getBlockEntity(hit.blockPos) as? CheckpointEntity)?.code ?: -1
                checkpointName(code, block.block.name)
            }

            else -> {
                null
            }
        }
    }

    private fun checkpointName(code: Int, label: Component): Component = if (code < 0) {
        label
    } else {
        Component.translatable("orienteeringmod.target.checkpoint", code)
    }

    /** Rotate the needle and tick marks with the view while keeping the cardinal letters upright. */
    private fun compass(graphics: GuiGraphicsExtractor, client: Minecraft) {
        val radius = COMPASS_SIZE / 2
        val inset = radius + COMPASS_MARGIN
        val width = graphics.guiWidth()
        val x = if (corner.right) {
            width - inset
        } else {
            inset
        }
        val y = if (!corner.bottom) {
            inset
        } else if (width / 2 - HOTBAR_HALF_WIDTH_WITH_OFFHAND < COMPASS_MARGIN + COMPASS_SIZE) {
            graphics.guiHeight() - HOTBAR_HEIGHT - inset
        } else {
            graphics.guiHeight() - inset
        }

        val angle = Math.toRadians(180.0 - client.gameRenderer.mainCamera().yRot())
        val pose = graphics.pose()
        pose.pushMatrix().translate(x.toFloat(), y.toFloat())
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, compassDial, -radius, -radius, COMPASS_SIZE, COMPASS_SIZE)
        pose.rotate(angle.toFloat())
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, compassRose, -radius, -radius, COMPASS_SIZE, COMPASS_SIZE)
        pose.popMatrix()

        val northX = (sin(angle) * LABEL_RADIUS).roundToInt()
        val northY = (-cos(angle) * LABEL_RADIUS).roundToInt()
        val font = client.font
        val labelY = y - font.lineHeight / 2
        val ivory = 0xfff5edd8.toInt()
        graphics.centeredText(font, "N", x + northX, labelY + northY, 0xffff9880.toInt())
        graphics.centeredText(font, "E", x - northY, labelY + northX, ivory)
        graphics.centeredText(font, "S", x - northX, labelY - northY, ivory)
        graphics.centeredText(font, "W", x + northY, labelY - northX, ivory)
    }
}
