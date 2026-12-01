package com.poamc.orienteeringmod.client.mixin;

import com.poamc.orienteeringmod.game.CourseMaps;
import com.poamc.orienteeringmod.client.HeldCourseMaps;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Hooks first-person map rendering: resets the projection cache per frame, fits a single-handed
 * sheet inside the window and draws the course paper instead of the vanilla map.
 */
@Mixin(FirstPersonHandsAndItemsRenderer.class)
public abstract class CourseMapPoseMixin {
    @Inject(method = "submitHandsWithItems", at = @At("HEAD"))
    private void beginHandFrame(CallbackInfo callback) {
        HeldCourseMaps.beginFrame();
    }

    @Inject(method = "renderMap", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitCustomGeometry(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;Lnet/minecraft/client/renderer/SubmitNodeCollector$CustomGeometryRenderer;)V"))
    private void fitCoursePaper(
            PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int lightCoords, ItemStack itemStack,
            boolean mainHand, FirstPersonHandsAndItemsRenderState state, CallbackInfo callback
    ) {
        HeldCourseMaps.fitOneHand(itemStack, poseStack, mainHand, state.offHandItem.isEmpty());
    }

    @Inject(method = "renderMap", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/MapRenderer;render(Lnet/minecraft/client/renderer/state/MapRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ZI)V"), cancellable = true)
    private void drawCourseMap(
            PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int lightCoords, ItemStack itemStack,
            boolean mainHand, FirstPersonHandsAndItemsRenderState state, CallbackInfo callback
    ) {
        if (HeldCourseMaps.render(itemStack, mainHand, poseStack, submitNodeCollector, lightCoords)) {
            callback.cancel();
        }
    }

    @WrapOperation(method = "submitArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;has(Lnet/minecraft/core/component/DataComponentType;)Z"))
    private boolean useMapPose(ItemStack stack, DataComponentType<?> component, Operation<Boolean> original) {
        return original.call(stack, component) || (component == DataComponents.MAP_ID && stack.has(CourseMaps.INSTANCE.getReference()));
    }
}
