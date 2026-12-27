package dev.kizuna.meridian.medical;

import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 伤着的人常驻的姿态：吊着的手臂收在胸前，拄拐的人一步一拐。每 tick 对一次，该放的放、不该放的收。
 * 拄拐走路按走过的水平距离推进度，不按时间放，所以快慢变了拐尖也不打滑；倒着走就倒着推。
 */
public final class Postures {
    /** 拄拐时伤的是哪条腿（left、right），同步给看得见的客户端；没在拄是没有。拐总画在好腿那侧的手里。 */
    static final AttachmentType<String> CRUTCH = AttachmentRegistry.create(MedicalMod.id("crutch_leg"),
            builder -> builder.syncWith(ByteBufCodecs.STRING_UTF8, AttachmentSyncPredicate.all()));
    private static final Map<UUID, State> STATES = new HashMap<>();

    private Postures() {
        // 只有静态调用。
    }

    /** 提早登记附着数据，道理同 {@link Handling#register()}。 */
    static void register() {
        // 载入本类时已登记。
    }

    private static final class State {
        private final Stride stride = new Stride();
        /** 拐杖帮得上的那条伤腿，每秒由 {@link BrokenLimbs} 定一次；空的是帮不上。 */
        private String leg = "";
        private String sling = "";
        private String crutch = "";
    }

    static void leg(ServerPlayer player, Optional<String> leg) {
        if (leg.isPresent() || STATES.containsKey(player.getUUID())) {
            STATES.computeIfAbsent(player.getUUID(), id -> new State()).leg = leg.orElse("");
        }
    }

    static void tick(ServerPlayer player, boolean treating) {
        String slung = MedicalCare.care(player).slung();
        State state = STATES.get(player.getUUID());
        if (state == null) {
            if (slung.isEmpty()) {
                return;
            }
            state = new State();
            STATES.put(player.getUUID(), state);
        }
        state.stride.step(player.position(), player.yBodyRot, player.onGround());
        boolean alive = player.isAlive() && !player.isSpectator();
        state.sling = change(player, state.sling, alive && !slung.isEmpty()
                ? "medical_sling_hold_" + CareMotion.side(slung.equals(ArmSlings.LEFT)) : "");
        boolean leaning = alive && !treating && !state.leg.isEmpty() && Crutches.held(player)
                && state.stride.grounded() && !player.isPassenger() && !player.isSleeping() && !player.isSwimming()
                && !player.isFallFlying() && !player.isCrouching() && !ArmSlings.onGoodSide(slung, state.leg);
        lean(player, state, leaning);
        if (!leaning && state.leg.isEmpty() && slung.isEmpty()) {
            STATES.remove(player.getUUID());
        }
    }

    private static void lean(ServerPlayer player, State state, boolean leaning) {
        if (!leaning) {
            state.crutch = change(player, state.crutch, "");
            if (player.hasAttached(CRUTCH)) {
                player.removeAttached(CRUTCH);
            }
            return;
        }
        if (!state.leg.equals(player.getAttached(CRUTCH))) {
            player.setAttached(CRUTCH, state.leg);
        }
        if (!state.stride.walking()) {
            state.crutch = change(player, state.crutch, "medical_crutch_idle_" + state.leg);
            return;
        }
        String walk = "medical_crutch_walk_" + state.leg;
        if (!state.crutch.equals(walk) && !state.crutch.isEmpty()) {
            ServerPlayerAnimations.stop(player, state.crutch);
        }
        state.crutch = walk;
        ServerPlayerAnimations.scrub(player, walk, state.stride.progress());
    }

    /** 从 current 换到 wanted（空的是不放），返回换完在放哪段。 */
    private static String change(ServerPlayer player, String current, String wanted) {
        if (current.equals(wanted)) {
            return current;
        }
        if (!current.isEmpty()) {
            ServerPlayerAnimations.stop(player, current);
        }
        if (!wanted.isEmpty()) {
            ServerPlayerAnimations.play(player, wanted);
        }
        return wanted;
    }

    /** 退出、换了身体：PA 那边的登记跟着没了，下次从头放。 */
    static void forget(UUID player) {
        STATES.remove(player);
    }

    /** 拄拐时伤的是哪条腿；没在拄是空的。 */
    public static Optional<String> crutchLeg(LivingEntity entity) {
        return Optional.ofNullable(entity.getAttached(CRUTCH));
    }
}
