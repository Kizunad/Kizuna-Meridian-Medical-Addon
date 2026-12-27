package dev.kizuna.meridian.medical.client;

import dev.kizuna.meridian.medical.BrokenLimbs;
import dev.kizuna.meridian.medical.LimbGait;
import dev.kizuna.meridian.medical.LimbSwing;
import dev.kizuna.meridian.medical.Postures;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.util.Mth;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 把服务端同步来的姿势通道（{@link BrokenLimbs#GAIT}）变成看得见的甩臂和跛行。
 * 每 tick 按每个玩家身体朝向下的位移和拧身推一次摆（{@link LimbSwing}），画的时候在原版 setupAnim 之后改手臂、腿和上身：
 * 断臂整条不听使唤，原版的摆臂、持物抬手都不要了，只剩被身子带着荡；断腿步子收小、往外拖，着地那半步上身一沉一晃。
 * 播着动作剪辑时剪辑照常盖在上面（动作模组以原版姿势为底，写了轨道的骨头用剪辑的）。
 */
public final class BrokenLimbMotion {
    private static final Map<Integer, LimbSwing> SWINGS = new HashMap<>();

    private BrokenLimbMotion() {
        // 客户端入口里登记一次。
    }

    static void register() {
        ClientTickEvents.END_LEVEL_TICK.register(BrokenLimbMotion::tick);
    }

    private static void tick(ClientLevel level) {
        Set<Integer> seen = new HashSet<>();
        for (AbstractClientPlayer player : level.players()) {
            LimbGait gait = player.getAttachedOrElse(BrokenLimbs.GAIT, LimbGait.NONE);
            LimbSwing swing = SWINGS.get(player.getId());
            if (gait.isNone() && (swing == null || swing.settled())) {
                SWINGS.remove(player.getId());
                continue;
            }
            if (swing == null) {
                swing = new LimbSwing();
                SWINGS.put(player.getId(), swing);
            }
            seen.add(player.getId());
            double yaw = Math.toRadians(player.yBodyRot);
            double dx = player.getX() - player.xo;
            double dz = player.getZ() - player.zo;
            // 原版朝向：yaw 0 面朝 +Z，右手边是 -X。
            double forward = -Math.sin(yaw) * dx + Math.cos(yaw) * dz;
            double side = -Math.cos(yaw) * dx - Math.sin(yaw) * dz;
            double twist = Math.toRadians(Mth.wrapDegrees(player.yBodyRot - player.yBodyRotO));
            swing.tick(forward, side, twist, player.walkAnimation.position(), player.walkAnimation.speed(), gait);
        }
        SWINGS.keySet().retainAll(seen);
    }

    /** PlayerModel.setupAnim 之后调。 */
    public static void apply(PlayerModel model, AvatarRenderState state) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || state.isPassenger || state.isVisuallySwimming || state.isFallFlying) {
            return;
        }
        if (!(client.level.getEntity(state.id) instanceof AbstractClientPlayer player)) {
            return;
        }
        LimbGait gait = player.getAttachedOrElse(BrokenLimbs.GAIT, LimbGait.NONE);
        if (gait.isNone()) {
            return;
        }
        float partial = state.ageInTicks - Mth.floor(state.ageInTicks);
        LimbSwing swing = SWINGS.get(state.id);
        if (swing != null) {
            if (gait.rightArm() > 0) {
                model.rightArm.xRot = (float) swing.rightX(partial);
                model.rightArm.yRot = 0;
                model.rightArm.zRot = (float) swing.rightZ(partial);
            }
            if (gait.leftArm() > 0) {
                model.leftArm.xRot = (float) swing.leftX(partial);
                model.leftArm.yRot = 0;
                model.leftArm.zRot = (float) swing.leftZ(partial);
            }
        }
        if (Postures.crutchLeg(player).isEmpty()) {
            // 拄着拐时，跛的样子已经画在拄拐的剪辑里。
            limp(model, state, gait);
        }
    }

    private static void limp(PlayerModel model, AvatarRenderState state, LimbGait gait) {
        if (gait.leftLeg() <= 0 && gait.rightLeg() <= 0) {
            return;
        }
        double phase = state.walkAnimationPos * 0.6662;
        double speed = Math.min(1, state.walkAnimationSpeed);
        double dip = 0;
        double lurch = 0;
        if (gait.rightLeg() > 0) {
            model.rightLeg.xRot = (float) LimbSwing.limpLegX(model.rightLeg.xRot, gait.rightLeg());
            model.rightLeg.zRot += (float) LimbSwing.limpLegOut(gait.rightLeg());
            double stance = LimbSwing.stance(phase);
            dip += LimbSwing.dip(stance, gait.rightLeg(), speed);
            // 模型里右侧是 -X。
            lurch -= LimbSwing.lurch(stance, gait.rightLeg(), speed);
        }
        if (gait.leftLeg() > 0) {
            model.leftLeg.xRot = (float) LimbSwing.limpLegX(model.leftLeg.xRot, gait.leftLeg());
            model.leftLeg.zRot -= (float) LimbSwing.limpLegOut(gait.leftLeg());
            double stance = LimbSwing.stance(phase + Math.PI);
            dip += LimbSwing.dip(stance, gait.leftLeg(), speed);
            lurch += LimbSwing.lurch(stance, gait.leftLeg(), speed);
        }
        float down = (float) dip;
        float across = (float) lurch;
        for (var part : new net.minecraft.client.model.geom.ModelPart[] {model.head, model.body, model.rightArm,
                model.leftArm}) {
            part.y += down;
            part.x += across;
        }
    }
}
