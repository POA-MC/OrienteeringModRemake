package com.poamc.orienteeringmod.client

import com.poamc.orienteeringmod.OrienteeringMod.id
import com.poamc.orienteeringmod.map.PaperPoint
import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.KeyMapping
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import java.util.Locale

/** Key bindings for rotating, zooming and inspecting held maps, plus compass toggles. */
internal object NavigationKeys {
    private val category = KeyMapping.Category.register(id("navigation"))
    private fun binding(name: String, code: Int) =
        KeyMappingHelper.registerKeyMapping(KeyMapping("key.orienteeringmod.$name", code, category))

    val inspect = binding("inspect", InputConstants.KEY_H)
    val left = binding("rotate_left", InputConstants.KEY_J)
    val right = binding("rotate_right", InputConstants.KEY_K)
    val position = binding("compass_position", InputConstants.KEY_U)
    val visible = binding("compass_visible", InputConstants.KEY_I)

    fun register() {
        ClientTickEvents.END_CLIENT_TICK.register tick@{ client ->
            if (client.gui.screen() != null) {
                return@tick
            }
            while (left.consumeClick()) {
                rotate(-1)
            }
            while (right.consumeClick()) {
                rotate(1)
            }
            while (position.consumeClick()) {
                RaceHud.moveCompass()
            }
            while (visible.consumeClick()) {
                RaceHud.toggleCompass()
            }
            val open = inspect.consumeClick() && client.options.cameraType.isFirstPerson
            if (open && HeldCourseMaps.heldHashes().isNotEmpty()) {
                client.gui.setScreen(MapInspectionScreen())
            }
        }
    }

    fun rotate(turns: Int) = HeldCourseMaps.views().forEach { it.rotate(turns) }
}

/** Transparent in-game screen that unlocks the cursor so held maps can be panned and zoomed. */
internal class MapInspectionScreen : Screen(Component.translatable("key.orienteeringmod.inspect")) {
    private data class Drag(val hand: InteractionHand, val hash: String, var anchor: PaperPoint)

    private var drag: Drag? = null

    override fun isPauseScreen() = false
    override fun isInGameUi() = true
    override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {}

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val help = Component.translatable(
            "orienteeringmod.map.controls", NavigationKeys.inspect.translatedKeyMessage,
            NavigationKeys.left.translatedKeyMessage, NavigationKeys.right.translatedKeyMessage
        )
        val scales = HeldCourseMaps.views().joinToString("  /  ") { String.format(Locale.ROOT, "%.2f×", it.zoom) }
        graphics.centeredText(font, help, width / 2, 4, -1)
        graphics.centeredText(font, scales, width / 2, 15, -1)
    }

    override fun tick() {
        if (HeldCourseMaps.heldHashes().isEmpty()) {
            onClose()
        }
    }

    override fun keyPressed(event: KeyEvent): Boolean =
        useBinding { it.matches(event) } || super.keyPressed(event)

    private fun useBinding(matches: (KeyMapping) -> Boolean): Boolean {
        when {
            matches(NavigationKeys.inspect) -> {
                onClose()
            }

            matches(NavigationKeys.left) -> {
                NavigationKeys.rotate(-1)
            }

            matches(NavigationKeys.right) -> {
                NavigationKeys.rotate(1)
            }

            matches(NavigationKeys.position) -> {
                RaceHud.moveCompass()
            }

            matches(NavigationKeys.visible) -> {
                RaceHud.toggleCompass()
            }

            else -> {
                return false
            }
        }
        return true
    }

    /** Find the held sheet under the cursor, preferring the one nearest its paper center. */
    private fun hit(x: Double, y: Double): Drag? {
        val hit = HeldCourseMaps.papers.entries.filter { (_, paper) ->
            val point = paper.at(x, y, width, height)
            point != null && point.x in 0.0..1.0 && point.y in 0.0..1.0
        }.minByOrNull { it.value.centerDistance(x, y, width, height) } ?: return null
        val point = hit.value.at(x, y, width, height) ?: return null
        return Drag(hit.key, hit.value.hash, point)
    }

    override fun mouseScrolled(x: Double, y: Double, scrollX: Double, scrollY: Double): Boolean {
        val selected = hit(x, y)
        if (selected == null) {
            HeldCourseMaps.views().forEach { it.scroll(PaperPoint.CENTER, scrollY) }
        } else {
            CourseMapTextures.view(selected.hash)?.scroll(selected.anchor, scrollY)
        }
        return true
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (useBinding { it.matchesMouse(event) }) {
            return true
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            drag = hit(event.x(), event.y())
        }
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        val selected = drag ?: return false
        val paper = HeldCourseMaps.papers[selected.hand]?.takeIf { it.hash == selected.hash } ?: return false
        val point = paper.at(event.x(), event.y(), width, height) ?: return false
        CourseMapTextures.view(paper.hash)?.drag(selected.anchor, point)
        selected.anchor = point
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            drag = null
        }
        return true
    }
}
