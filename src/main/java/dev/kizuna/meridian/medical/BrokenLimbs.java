package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.healing.fabric.HealingFabric;
import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.healing.injury.InjuryGroup;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

/**
 * 断了没上夹板的肢体：手臂甩、腿跛。服务端每秒按身体算一次姿势通道 {@link LimbGait}，同步给所有看得见的客户端。
 * 吊着吊臂带的手臂不甩。「断」和夹板一个口径：这一处 HP 不高于上限的 broken_ratio，且不在接骨中；接骨中被打回零又算断。
 * 手臂看「臂 + 手」两组，腿看腿组里 left_/right_ 开头的部位；骨盆断了两条腿都跛。
 * 轻重按这条肢体还能发力的肌肉算：每块取力量、爆发、耐力和基础值之比的平均再乘动作速度曲线（和读条手速同一算法），
 * 整条肢体取平均；越没力气甩得越狠、跛得越重。伤势、疲劳、成长和增减益已由 Framework 算进这三项。
 */
public final class BrokenLimbs {
    private static final String LEFT = "left_";
    private static final String RIGHT = "right_";
    static final StreamCodec<ByteBuf, LimbGait> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.FLOAT, LimbGait::leftArm, ByteBufCodecs.FLOAT, LimbGait::rightArm,
            ByteBufCodecs.FLOAT, LimbGait::leftLeg, ByteBufCodecs.FLOAT, LimbGait::rightLeg, LimbGait::new);

    public static final AttachmentType<LimbGait> GAIT = AttachmentRegistry.create(MedicalMod.id("limb_gait"),
            builder -> builder.syncWith(STREAM_CODEC, AttachmentSyncPredicate.all()));

    private BrokenLimbs() {
        // 每秒由外治流程调一次。
    }

    static void register() {
        // 只为触发类加载、登记附着类型。
    }

    /** 这名玩家此刻的姿势通道；没有时是 {@link LimbGait#NONE}。 */
    public static LimbGait of(ServerPlayer player) {
        return player.getAttachedOrElse(GAIT, LimbGait.NONE);
    }

    /** 按此刻的身体和接骨状态重算并存下；没变不写（每写一次都要发给看得见的人）。宿主这会儿答不出就保持上一秒的值。 */
    public static void refresh(ServerPlayer player) {
        Optional<MedicalBody.Bound> bound;
        try {
            bound = MedicalBody.inspect(player);
        } catch (MedicalBody.Unavailable paused) {
            return;
        }
        LimbGait gait = bound.map(found -> compute(found.body(), HealingFabric.config().injury(),
                MedicalCare.care(player), MedicalMod.config().splint().brokenRatio())).orElse(LimbGait.NONE);
        Optional<String> leg = Crutches.held(player) && bound.isPresent()
                ? oneLegDown(gait, MedicalCare.care(player), HealingFabric.config().injury()) : Optional.empty();
        boolean helping = leg.isPresent();
        Crutches.project(player, helping);
        Postures.leg(player, leg);
        if (helping) {
            gait = gait.onCrutch(MedicalMod.config().crutch().limpShare());
        }
        if (gait.equals(of(player))) {
            return;
        }
        if (gait.isNone()) {
            player.removeAttached(GAIT);
        } else {
            player.setAttached(GAIT, gait);
        }
    }

    /** 恰好一条腿断了或在接骨：是哪条（left、right）。骨盆断了两条腿都跛，不算。 */
    static Optional<String> oneLegDown(LimbGait gait, CareState care, InjuryConfig injury) {
        List<String> legs = injury.parts().get(InjuryGroup.LEG);
        boolean left = gait.leftLeg() > 0 || side(legs, LEFT).stream().anyMatch(care.setting()::containsKey);
        boolean right = gait.rightLeg() > 0 || side(legs, RIGHT).stream().anyMatch(care.setting()::containsKey);
        return left == right ? Optional.empty() : Optional.of(CareMotion.side(left));
    }

    static LimbGait compute(BodyMessages.BodySnapshot message, InjuryConfig injury, CareState care,
                            double brokenRatio) {
        Map<String, Double> hp = CareTargets.hp(message);
        Map<String, Double> maxima = CareTargets.maxima(message);
        Map<InjuryGroup, List<String>> parts = injury.parts();
        Set<String> leftArm = union(parts.get(InjuryGroup.LEFT_ARM), parts.get(InjuryGroup.LEFT_HAND));
        Set<String> rightArm = union(parts.get(InjuryGroup.RIGHT_ARM), parts.get(InjuryGroup.RIGHT_HAND));
        Set<String> leftLeg = side(parts.get(InjuryGroup.LEG), LEFT);
        Set<String> rightLeg = side(parts.get(InjuryGroup.LEG), RIGHT);
        boolean hip = anyLoose(Set.copyOf(parts.get(InjuryGroup.HIP)), hp, maxima, care, brokenRatio);
        BodySnapshot body = BodyProtobuf.fromMessage(message);
        return new LimbGait(
                severity(!care.slung().equals(ArmSlings.LEFT) && anyLoose(leftArm, hp, maxima, care, brokenRatio), body, leftArm),
                severity(!care.slung().equals(ArmSlings.RIGHT) && anyLoose(rightArm, hp, maxima, care, brokenRatio), body, rightArm),
                severity(hip || anyLoose(leftLeg, hp, maxima, care, brokenRatio), body, leftLeg),
                severity(hip || anyLoose(rightLeg, hp, maxima, care, brokenRatio), body, rightLeg));
    }

    private static float severity(boolean loose, BodySnapshot body, Set<String> limb) {
        if (!loose) {
            return 0;
        }
        // 这条肢体一块能发力的肌肉都没有（构型里没写肌肉）：按完全没力气算。
        return LimbGait.severity(control(body, limb).orElse(0));
    }

    private static OptionalDouble control(BodySnapshot body, Set<String> limb) {
        return body.structure().tissues().stream()
                .filter(tissue -> limb.contains(tissue.partId().value()) && working(tissue.capacity()))
                .mapToDouble(tissue -> TreatingPace.muscle(TissueCapabilities.available(body, tissue.id()),
                        tissue.capacity(), TissueCapabilities.tempoMultiplier(body, tissue.id())))
                .average();
    }

    private static boolean working(Anatomy.TissueCapacity capacity) {
        // 皮肤、骨骼这类不发力的组织三项都是零，不算。
        return capacity.strengthNewtons() > 0 && capacity.burstWatts() > 0 && capacity.enduranceJoules() > 0;
    }

    private static boolean anyLoose(Set<String> limb, Map<String, Double> hp, Map<String, Double> maxima,
                                    CareState care, double brokenRatio) {
        for (String partId : limb) {
            if (hp.containsKey(partId) && CareTargets.broken(hp.get(partId), maxima.get(partId), brokenRatio)
                    && !care.setting().containsKey(partId)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> union(List<String> first, List<String> second) {
        Set<String> all = new HashSet<>(first);
        all.addAll(second);
        return all;
    }

    private static Set<String> side(List<String> legs, String prefix) {
        Set<String> picked = new HashSet<>();
        for (String partId : legs) {
            if (partId.startsWith(prefix)) {
                picked.add(partId);
            }
        }
        return picked;
    }
}
