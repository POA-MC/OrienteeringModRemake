package com.poamc.orienteeringmod.client.mixin;

import com.poamc.orienteeringmod.client.HeldCourseMaps;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Replaces the vanilla map icon with the course map's own texture, rotation and zoom. */
@Mixin(GuiGraphicsExtractor.class)
public abstract class CourseMapIconMixin {
    @Inject(method = "item(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;III)V", at = @At("HEAD"), cancellable = true)
    private void drawPaperIcon(LivingEntity owner, Level level, ItemStack itemStack, int x, int y, int seed, CallbackInfo callback) {
        if (HeldCourseMaps.icon((GuiGraphicsExtractor) (Object) this, itemStack, x, y)) {
            callback.cancel();
        }
    }
}
