package immersive_machinery.mixin.client;

import immersive_machinery.entity.Copperfin;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.Fluid;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
public abstract class EntityMixin {
    @Shadow @Nullable public abstract Entity getVehicle();

    @Inject(method = "isEyeInFluid", at = @At("HEAD"), cancellable = true)
    private void immersive_machinery$isEyeInFluid(TagKey<Fluid> fluidTag, CallbackInfoReturnable<Boolean> cir) {
        // Only while the hull is actually supplying air. Suppressing this unconditionally is what
        // made a Copperfin pilot un-drownable: with the eye never counted as submerged, vanilla
        // never drains their breath, so running the tanks dry would have had no consequence at all.
        if (getVehicle() instanceof Copperfin copperfin && copperfin.hasBreathableAir()) {
            cir.setReturnValue(false);
        }
    }
}
