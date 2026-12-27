package dev.kizuna.meridian.medical.client.mixin;

import dev.kizuna.meridian.medical.client.HandProps;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 外治时把手里该有的东西填进渲染状态的两手；动画仓在这之后才取手持物。 */
@Mixin(ArmedEntityRenderState.class)
public abstract class HandPropsMixin {
    @Inject(method = "extractArmedEntityRenderState", at = @At("TAIL"))
    private static void meridianMedical$props(LivingEntity entity, ArmedEntityRenderState state,
                                              ItemModelResolver resolver, float partialTick, CallbackInfo info) {
        HandProps.fill(entity, state, resolver, partialTick);
    }
}
