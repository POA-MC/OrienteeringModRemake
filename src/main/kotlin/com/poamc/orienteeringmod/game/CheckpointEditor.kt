package com.poamc.orienteeringmod.game

import com.google.gson.JsonPrimitive
import com.mojang.serialization.JsonOps
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.dialog.*
import net.minecraft.server.dialog.action.CommandTemplate
import net.minecraft.server.dialog.action.ParsedTemplate
import net.minecraft.server.dialog.input.TextInput
import net.minecraft.server.level.ServerPlayer
import java.util.*

object CheckpointEditor {
    private fun canEdit(player: ServerPlayer, pos: BlockPos): Boolean {
        val authorized = RaceServer.active?.organizer(player.gameProfile.name, player.isOperator()) ?: player.mayBuild()
        return authorized && !player.isSpectator && player.level().mayInteract(player, pos)
    }

    fun open(player: ServerPlayer, pos: BlockPos) {
        if (!canEdit(player, pos)) {
            return
        }
        val title = Component.translatable("orienteeringmod.checkpoint.title")
        val number =
            TextInput(180, Component.translatable("orienteeringmod.checkpoint.number"), true, "", 3, Optional.empty())
        val dialog = CommonDialogData(
            title,
            Optional.empty(),
            true,
            false,
            DialogAction.CLOSE,
            emptyList(),
            listOf(Input("code", number))
        )
        val command = "/ORT setPoint ${pos.x} ${pos.y} ${pos.z} $(code)"
        val template = ParsedTemplate.CODEC.parse(JsonOps.INSTANCE, JsonPrimitive(command)).getOrThrow()
        val save =
            ActionButton(CommonButtonData(CommonComponents.GUI_DONE, 100), Optional.of(CommandTemplate(template)))
        val cancel = ActionButton(CommonButtonData(CommonComponents.GUI_CANCEL, 100), Optional.empty())
        player.openDialog(Holder.direct(ConfirmationDialog(dialog, save, cancel)))
    }

    fun assign(player: ServerPlayer, pos: BlockPos, code: Int) {
        require(canEdit(player, pos) && player.isWithinBlockInteractionRange(pos, 0.0)) {
            "请在可以布设检查点的位置近距离编号"
        }
        val checkpoint = player.level().getBlockEntity(pos) as? CheckpointEntity
            ?: throw IllegalArgumentException("目标不是检查点")
        checkpoint.assign(code)
    }
}
