package dev.kizuna.meridian.medical;

import dev.kizuna.meridian.healing.injury.InjuryConfig;
import dev.kizuna.meridian.healing.injury.InjuryGroup;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 吊臂带：把一条断了（或在接骨）的手臂吊在胸前。吊着就不甩，这只手不能出招、不能用兵器；一次只吊一条，
 * 接骨中挨了不到门槛的一下，打光了也不作废。随时能取下，取下的吊臂带退回背包。
 */
public final class ArmSlings {
    static final String LEFT = "left_forearm";
    static final String RIGHT = "right_forearm";

    private ArmSlings() {
        // 只有静态规则。
    }

    /** 吊哪条：断了或在接骨的手臂，两条都是时先吊不惯用的那条；已经吊着一条就不再吊。 */
    static Optional<String> choose(BodySnapshot body, InjuryConfig injury, CareState care, boolean mainArmLeft,
                                   double brokenRatio) {
        if (!care.slung().isEmpty()) {
            return Optional.empty();
        }
        return (mainArmLeft ? List.of(RIGHT, LEFT) : List.of(LEFT, RIGHT)).stream()
                .filter(forearm -> needed(forearm, body, injury, care, brokenRatio)).findFirst();
    }

    static boolean needed(String forearm, BodySnapshot body, InjuryConfig injury, CareState care,
                          double brokenRatio) {
        Map<String, Double> hp = CareTargets.hp(body);
        Map<String, Double> maxima = CareTargets.maxima(body);
        Map<InjuryGroup, List<String>> parts = injury.parts();
        boolean left = forearm.equals(LEFT);
        for (InjuryGroup group : left ? List.of(InjuryGroup.LEFT_ARM, InjuryGroup.LEFT_HAND)
                : List.of(InjuryGroup.RIGHT_ARM, InjuryGroup.RIGHT_HAND)) {
            for (String partId : parts.get(group)) {
                if (care.setting().containsKey(partId) || hp.containsKey(partId)
                        && CareTargets.broken(hp.get(partId), maxima.get(partId), brokenRatio)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 这一处是不是在吊着的那条手臂上（臂和手都算）。 */
    static boolean covers(CareState care, String partId, InjuryConfig injury) {
        if (care.slung().isEmpty()) {
            return false;
        }
        boolean left = care.slung().equals(LEFT);
        return injury.parts().get(left ? InjuryGroup.LEFT_ARM : InjuryGroup.RIGHT_ARM).contains(partId)
                || injury.parts().get(left ? InjuryGroup.LEFT_HAND : InjuryGroup.RIGHT_HAND).contains(partId);
    }

    /** 好腿那侧的手臂吊着，拄不了拐。 */
    static boolean onGoodSide(String slung, String leg) {
        return slung.equals(leg.equals("left") ? ArmSlings.RIGHT : ArmSlings.LEFT);
    }

    /** 这只手是不是吊着：功法起手、挥手、用兵器都按它拦。 */
    public static boolean holds(LivingEntity entity, InteractionHand hand) {
        String slung = MedicalCare.care(entity).slung();
        if (slung.isEmpty()) {
            return false;
        }
        boolean mainSlung = slung.equals(LEFT) == (entity.getMainArm() == HumanoidArm.LEFT);
        return mainSlung == (hand == InteractionHand.MAIN_HAND);
    }
}
