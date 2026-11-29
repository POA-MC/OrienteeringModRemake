package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.OrienteeringMod.id
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents
import net.fabricmc.fabric.api.`object`.builder.v1.block.entity.FabricBlockEntityTypeBuilder
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.CreativeModeTabs
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.VoxelShape

enum class Station(val path: String) {
    START("start"), CHECKPOINT("checkpoint"), FINISH("finish"), RESULTS("main_station"), MAPS("map_dispenser")
}

object Stations {
    lateinit var checkpointType: BlockEntityType<CheckpointEntity>
        private set

    fun kind(state: BlockState): Station? = (state.block as? StationBlock)?.kind

    fun register() {
        val blocks = Station.entries.associateWith { kind ->
            val blockKey = ResourceKey.create(Registries.BLOCK, id(kind.path))
            val properties = BlockBehaviour.Properties.of().setId(blockKey).strength(1.5f).noOcclusion()
            val block = if (kind == Station.CHECKPOINT) {
                CheckpointBlock(properties)
            } else {
                StationBlock(properties, kind)
            }
            Registry.register(BuiltInRegistries.BLOCK, blockKey, block)
            val itemKey = ResourceKey.create(Registries.ITEM, id(kind.path))
            val item = BlockItem(block, Item.Properties().setId(itemKey).useBlockDescriptionPrefix())
            Registry.register(BuiltInRegistries.ITEM, itemKey, item)
            block
        }
        checkpointType = Registry.register(
            BuiltInRegistries.BLOCK_ENTITY_TYPE, id("checkpoint"),
            FabricBlockEntityTypeBuilder.create(::CheckpointEntity, blocks.getValue(Station.CHECKPOINT)).build()
        )
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register { output ->
            blocks.values.forEach { output.accept(it) }
        }
    }
}

private open class StationBlock(properties: Properties, val kind: Station) : Block(properties) {
    override fun useWithoutItem(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        hit: BlockHitResult
    ): InteractionResult {
        if (player is ServerPlayer) {
            RaceServer.use(kind, player, pos)
        }
        return InteractionResult.SUCCESS
    }

    override fun getShape(state: BlockState, level: BlockGetter, pos: BlockPos, context: CollisionContext): VoxelShape =
        if (kind == Station.RESULTS || kind == Station.MAPS) {
            super.getShape(state, level, pos, context)
        } else {
            MARKER_SHAPE
        }

    companion object {
        private val MARKER_SHAPE = box(2.0, 0.0, 2.0, 14.0, 16.0, 14.0)
    }
}

private class CheckpointBlock(properties: Properties) : StationBlock(properties, Station.CHECKPOINT),
    EntityBlock {
    override fun newBlockEntity(pos: BlockPos, state: BlockState): BlockEntity = CheckpointEntity(pos, state)

    override fun setPlacedBy(level: Level, pos: BlockPos, state: BlockState, by: LivingEntity?, stack: ItemStack) {
        super.setPlacedBy(level, pos, state, by, stack)
        if (by is ServerPlayer) {
            CheckpointEditor.open(by, pos)
        }
    }
}

class CheckpointEntity(pos: BlockPos, state: BlockState) : BlockEntity(Stations.checkpointType, pos, state) {
    var code: Int = -1
        private set

    fun assign(value: Int) {
        require(code < 0) { "这个检查点已经编号为 $code" }
        require(value in 0..999) { "检查点编号必须在 0–999 之间" }
        code = value
        setChanged()
        level?.sendBlockUpdated(blockPos, blockState, blockState, Block.UPDATE_CLIENTS)
    }

    override fun getUpdatePacket(): ClientboundBlockEntityDataPacket = ClientboundBlockEntityDataPacket.create(this)

    override fun getUpdateTag(registries: HolderLookup.Provider): CompoundTag = saveWithoutMetadata(registries)

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putInt("code", code)
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        code = input.getIntOr("code", -1)
    }
}
