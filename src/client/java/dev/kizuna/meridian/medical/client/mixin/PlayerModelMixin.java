package dev.kizuna.meridian.medical.client.mixin;

import dev.kizuna.meridian.medical.client.BrokenLimbMotion;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 原版把走路、持物的姿势摆好以后，叠上断臂的甩和断腿的跛。 */
@Mixin(PlayerModel.class)
public abstract class PlayerModelMixin {
    @Inject(method = "setupAnim(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)V", at = @At("TAIL"))
    private void meridianMedical$brokenLimbs(AvatarRenderState state, CallbackInfo callback) {
        BrokenLimbMotion.apply((PlayerModel) (Object) this, state);
    }
}
