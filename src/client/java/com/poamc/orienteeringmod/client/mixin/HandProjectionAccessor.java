package com.poamc.orienteeringmod.client.mixin;

import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.Projection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the HUD projection so held papers can be projected to screen coordinates. */
@Mixin(GameRenderer.class)
public interface HandProjectionAccessor {
    @Accessor("hudProjection")
    Projection getOrienteeringHandProjection();
}
