package dev.kizuna.meridian.medical.clienttest.mixin;

import dev.kizuna.meridian.medical.clienttest.SideCamera;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 实拍定机位：原版算完镜头以后，有钉的值就换成钉的位置和朝向。 */
@Mixin(Camera.class)
public abstract class SideCameraMixin {
    @Shadow
    protected abstract void setPosition(Vec3 position);

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    @Inject(method = "update(Lnet/minecraft/client/DeltaTracker;)V", at = @At("TAIL"))
    private void meridianMedical$pin(DeltaTracker tracker, CallbackInfo callback) {
        SideCamera.Pin pin = SideCamera.pin();
        if (pin != null) {
            setRotation(pin.yaw(), pin.pitch());
            setPosition(pin.position());
        }
    }
}
