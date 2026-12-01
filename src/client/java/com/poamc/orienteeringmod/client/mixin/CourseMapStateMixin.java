package com.poamc.orienteeringmod.client.mixin;

import com.poamc.orienteeringmod.client.CourseMapTextures;
import com.poamc.orienteeringmod.game.CourseMaps;
import net.minecraft.client.player.FirstPersonHandsAndItems;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.state.MapRenderState;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Supplies the course map texture to the vanilla first-person map render state. */
@Mixin(FirstPersonHandsAndItems.class)
public abstract class CourseMapStateMixin {
    @Inject(method = "extractMapRenderState", at = @At("HEAD"), cancellable = true)
    private void extractCourseMap(LocalPlayer player, ItemStack itemStack, MapRenderState state, CallbackInfoReturnable<Boolean> result) {
        if (itemStack.has(CourseMaps.INSTANCE.getReference())) {
            result.setReturnValue(CourseMapTextures.extract(itemStack, state));
        }
    }
}
