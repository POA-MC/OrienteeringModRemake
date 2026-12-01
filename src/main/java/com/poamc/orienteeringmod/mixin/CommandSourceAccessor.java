package com.poamc.orienteeringmod.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes {@code CommandSourceStack} so commands can tell the server console
 * apart from a player and from redirects.
 */
@Mixin(CommandSourceStack.class)
public interface CommandSourceAccessor {
    @Accessor("source")
    CommandSource getOrienteeringCommandSource();
}
