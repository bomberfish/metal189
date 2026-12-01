package metal189.mixin;

import metal189.config.Config;
import metal189.world.Pipeline;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SuspendedParticle;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Hide Underwater Particles: no vanilla suspended particles in water with shaders on. The
 * engine draws the water surface in its own pass, so the particles would show through it as
 * sharp dark specks instead of being hidden by it.
 */
@Mixin(SuspendedParticle.UnderwaterProvider.class)
public class UnderwaterParticleMixin {
    @Inject(method = "createParticle(Lnet/minecraft/core/particles/SimpleParticleType;Lnet/minecraft/client/multiplayer/ClientLevel;DDDDDDLnet/minecraft/util/RandomSource;)Lnet/minecraft/client/particle/Particle;",
            at = @At("HEAD"), cancellable = true)
    private void metal189$hide(SimpleParticleType type, ClientLevel level, double x, double y, double z, double dx, double dy, double dz,
                               RandomSource random, CallbackInfoReturnable<Particle> cir) {
        if (Config.hideUnderwaterParticles && Pipeline.advanced()) cir.setReturnValue(null);
    }
}
