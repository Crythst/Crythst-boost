package io.mikaple.crythst.boost.mixin.client;

import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Reads the pending-update state of a display entity without ticking it. */
@Mixin(Display.class)
public interface DisplayTickStateAccessor {
    @Accessor("updateRenderState")
    boolean crythstboost$updateRenderState();

    @Accessor("updateStartTick")
    boolean crythstboost$updateStartTick();

    @Accessor("updateInterpolationDuration")
    boolean crythstboost$updateInterpolationDuration();

    @Accessor("interpolationDuration")
    int crythstboost$activeInterpolationDuration();

    @Accessor("interpolationStartClientTick")
    long crythstboost$interpolationStartTick();

    @Invoker("getPosRotInterpolationDuration")
    int crythstboost$posRotInterpolationDuration();
}
