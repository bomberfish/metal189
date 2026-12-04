package metal189.mixin;

import metal189.world.EntityDraws;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entities in Engine: players are drawn entity_translucent (for the skin's outer layer, which has
 * holes), which the engine leaves to Minecraft. Skins are opaque or clear, so while the engine draws
 * entities, players' bodies are drawn alpha-tested instead: the same picture, and the engine takes them
 * (lit with the world, shadowed, in reflections). A see-through player (invisible, seen by a spectator
 * or a teammate) stays translucent.
 */
@Mixin(LivingEntityRenderer.class)
public abstract class PlayerRenderTypeMixin {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Inject(method = "getRenderType", at = @At("RETURN"), cancellable = true)
    private void metal189$cutoutPlayer(LivingEntityRenderState state, boolean bodyVisible, boolean forceTransparent, boolean glowing,
                                       CallbackInfoReturnable<RenderType> cir) {
        if (!bodyVisible || forceTransparent || cir.getReturnValue() == null || !((Object) this instanceof AvatarRenderer) || !EntityDraws.active())
            return;
        cir.setReturnValue(RenderTypes.entityCutout(((LivingEntityRenderer) (Object) this).getTextureLocation(state)));
    }
}
